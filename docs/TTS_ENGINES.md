# TTS Engine Implementation Guide

Narra is designed to be engine-agnostic, and our goal is to support a wide variety of TTS engines. All speech synthesis is handled through the `TtsEngine` interface.

## The `TtsEngine` Interface

Every TTS implementation must reside in its own package under `com.<package>.tts` and implement the `TtsEngine` interface defined in the `domain` layer.

### Core Responsibilities
1. **Initialization**: Handle setup (e.g., connecting to the Android TTS service or loading ONNX models).
2. **Synthesis**: Convert text to audio.
3. **Voice Management**: Provide a list of available voices and handle selection.
4. **Lifecycle**: Properly release resources when the engine is no longer needed.

## Current Implementations

- **Android TTS** (`/tts/android`): Wraps `android.speech.tts.TextToSpeech`. Best for low latency and zero-download availability.
- **On-Device AI** (`/tts/ondevice`): Uses Sherpa-ONNX for high-quality offline synthesis. Supports various model types including VITS, Matcha, Kokoro, and more. Model files are large and **must never be bundled in the APK**; `ModelRepository` (separate from the `TtsEngine` interface) handles downloading, storing, and selecting them at runtime.
    - **Version and coordinate**: `sherpaOnnx = "v2.0.4"` in `gradle/libs.versions.toml`, resolved from JitPack as the Android AAR module `com.github.k2-fsa.sherpa-onnx:sherpa-onnx`. Do **not** use the aggregator `com.github.k2-fsa:sherpa-onnx` for 2.x: its POM pulls in the desktop JVM API (duplicate `com.k2fsa.sherpa.onnx` classes that D8 rejects) plus six desktop native bundles (~60 MB) that would be packaged into the APK. The AAR POM declares no dependencies and ships only the four Android ABIs.
    - **Update Check**: To check if a newer version of Sherpa-ONNX is available on GitHub, run: `./gradlew :app:checkSherpaUpdate`.
    - **Updating**: If an update is available, bump the `sherpaOnnx` version in `gradle/libs.versions.toml`. JitPack publishes the release tag with its `v` prefix (`v2.0.4`; plain `2.0.4` 404s), and `checkSherpaUpdate` normalizes that before comparing. No local `.aar` is vendored.
    - **Installs and storage**: Each install lives in `files/tts_models/<modelId>/`. A `.tar.bz2` bundle is downloaded into that directory and expanded in place, so peak usage is the archive plus the extracted tree (measured extracted/archive ratios are 1.16–1.21). Free space is checked against the download plus 1.25× the archive before any bytes are written, and again per tar entry from its header size, so a full volume fails as `NarraError.Storage.DiskFull` instead of a kernel `ENOSPC` halfway through a write. The check uses the filesystem's usable space, not `StorageManager.getAllocatableBytes()`: allocatable subtracts the volume's low-storage warning reserve (~260 MB on a 6 GB volume), which rejected installs that still had hundreds of MB free. `espeak-ng-data/` entries are skipped during extraction — the 2.x frontend uses the lexicon and never reads that tree, so skipping it saves ~18 MB and several hundred file writes per bundle. The archive is read through a 64 KB `BufferedInputStream` so bzip2 does not issue one syscall per compressed byte, and a single 64 KB buffer serves every entry write. Deleting a model also reclaims the language-scoped assets — `forced_aligners/<lang>/` (~47–60 MB) and the lexicon base plus its patched copy (~12 MB) — but only when no other downloaded model still uses that language; the reclaimed size is logged. On a `DiskFull` failure the repository deletes the staged directory (only the archive when a previously installed model was being re-downloaded), resets progress, and stores an error naming the required and available space; `cancelDownload` also resets progress, so a card cannot stay stuck on "Extracting archive…" when no worker is left to report. Extraction reports progress from compressed bytes consumed, so it makes a single pass over the archive.
    - **Required model files**: `SherpaTtsEngine.createModelConfig` passes absolute paths to the native library, which logs a warning and calls `abort()` when one is absent — a native crash no Kotlin `catch` can turn into `TtsState.Error`. `SherpaTtsEngine.requiredModelFiles` therefore lists the files each `TtsModelType` needs, and `initializeEngine` calls `missingModelFiles` *before* constructing `OfflineTts`, reporting "This voice is missing files it needs (…). Delete it and download it again." Keep the list aligned with `createModelConfig`. Matcha is the case that exposed this: `matcha-icefall-en_US-ljspeech.tar.bz2` contains only `model-steps-3.onnx` (renamed to `model.onnx`) and `tokens.txt`; the acoustic model needs a **separate vocoder**, so the catalog entry declares `vocoder.onnx` in `extraUrls` and `ModelRepositoryImpl` downloads `vocos-22khz-univ.onnx` (~54 MB) from the `vocoder-models` release alongside the archive. Without it the native log ends at `The vocoder '…/vocoder.onnx' does not exist` and the process dies with SIGABRT.
    - **Lexicons (2.x)**: 2.x removed the espeak-ng frontend, so `dataDir` (the `espeak-ng-data` directory inside Piper/Matcha archives) is deprecated and ignored. VITS, Matcha, Kokoro, Kitten, and ZipVoice models instead need a lexicon (word → phonemes) or pre-phonemized input; without one the native layer logs `phoneme_codepoints is empty, no lexicon, and no frontend available` and plays silence.
        - `ModelLexicons` maps a model's `language` to a lexicon file and `ModelRepository.ensureLexiconAvailable(language)` downloads it once into `files/tts_models/lexicons/`, returning its absolute path. Every model of that language shares the file (English uses `lexicon-en-us.txt`, ~6 MB, from the `tts-models` GitHub release). `ModelRepositoryImpl.downloadModel` fetches it as part of a model download, and `SherpaTtsEngine` asks for it again during initialization so models downloaded before the migration repair themselves.
        - The downloaded file is the **base** and is never modified. `ensureLexiconAvailable` builds the file the engine actually opens as three layers: the base, then any `LexiconSupplement` entries whose keys the base lacks, then the user's custom pronunciations appended last. When there is anything to add it returns a merged copy (`lexicon-en-us.narra.txt`) instead: it starts with a `# Narra lexicon supplement v<supplement version> <revision>` marker (the native parser skips `#` lines) and `LexiconPatcher` streams the base while only tracking the small supplement and user key sets, writes `<copy>.part`, and renames it into place so the engine never opens a half-written file. Precedence comes from the native loader: Sherpa-ONNX 2.0.4's `ParseLexiconFile` assigns `lexicon_[key] = ...`, so the last duplicate key wins. Supplements only add keys the base lacks and user entries are appended after them, so a user entry overrides both the base and the supplement. The copy is regenerated when the base is newer, the copy is missing or truncated, or the revision changes (a bump of `LexiconSupplement.VERSION`, an edit to the user list, or a bump of `ArpabetToIpa.VERSION`/`XsampaToIpa.VERSION`); if merging fails the repository logs it and returns the base, which still synthesizes.
        - Only languages listed in `ModelLexicons` are supported. For any other language the engine reports `TtsState.Error` rather than synthesizing silence. Add a language only when a lexicon can actually be sourced.
        - Coverage is word-based: the native layer reports `OOV word skipped` for anything the lexicon lacks and omits that word while the rest of the sentence still synthesizes. Only `,` `.` `!` `?` `;` `:` are stripped from a token before lookup; every other mark (`(`, `)`, quotes, brackets, `#`, `/`, …) stays part of the key, so `(or` misses and the whole word is dropped. `SpeechTextNormalizer` therefore separates those marks from the adjacent letters — see **Text normalization**. Do not assume arbitrary punctuation is tolerated just because commas are.
        - `LexiconSupplement` patches confirmed common-word holes (`her`, `or`, `per`, `seem`, `technician`, British `-ise` forms, `enquiries`, …). Its pronunciations are copied from related entries in the same downloaded lexicon (`or` from `ore`, `technician` from `technicians`, `organise` from `organize`); every key was checked against the live file before being added. The large lexicon itself is still a runtime download.
        - For the remaining holes, `SpeechTextPreparer` runs after `SpeechTextNormalizer` and uses `LexiconIndex` to rewrite only what the native engine would drop. The index holds sorted 64-bit hashes of the merged file's single-word keys (a little over 1 MB instead of ~168k strings) plus the components of its 690 multi-word entries, so phrase parts are treated as known. A hash collision can only make a genuinely OOV word look known (and get dropped as before); it never rewrites a real word. Rewriting rules: possessives keep the known singular stem (`company's` → `company`) and never emit a separate "s"; `s'` drops the apostrophe; contractions already in the lexicon (`it's`, `let's`) are kept; a plural uses its known singular before any compound split (`APIs` → `api`), and an all-caps acronym plural keeps its letters without the "s" (`GPUs` → `G P U`); hyphenated compounds stay as-is when every piece is known, otherwise the pieces are spaced so the native hyphen-join cannot hide a spelled word; short all-caps acronyms are spelled (`LLM` → `L L M`), including the few initialisms whose lowercase spelling is a common word (`US` → `U S`, `UN` → `U N`) — the native lookup is case-insensitive, so without that override it would read the word — while acronyms the lexicon already keys with a letter pronunciation (`ID`, `AI`, `TV`, `PC`, `UK`, `USA`) stay on the dictionary path; PascalCase and camelCase compounds split at their case boundaries (`OpenCode` → `Open Code`, `mienaiKnife` → `mienai Knife`) so each part is looked up — or falls back on its own — instead of the whole joined word being spelled out, while a joined spelling the lexicon already knows is left alone; unknown compounds are decomposed (`multimodal` → `multi modal`, `wokeness` → `woke ness`, `downloadable` → `download able`) or reduced to a known stem; everything else is spelled letter by letter (`Balaji` → `b a l a j i`). Words longer than 40 characters, and words whose non-ASCII letters cannot be ASCII-folded (`café` → `cafe` is folded; Greek or CJK is not), are left unchanged rather than mangled. Names that the lexicon lacks are pronounced by the letter-to-sound fallback on models that accept pre-phonemized input; see **Pre-phonemized synthesis**. ZipVoice and non-English models still spell.
        - Licensing: `lexicon-en-us.txt` is generated from CMUDict (BSD-2-Clause) plus the espeak-ng `en_list` (espeak-ng is GPL-3.0), and the release asset itself carries no license header. It is downloaded at runtime and never bundled or committed, so it is not redistributed in the APK. `LexiconSupplement` is hand-derived: each pronunciation copies the phonemes of a related entry from that same file (CMUDict itself was not consulted), so it shares the lexicon's provenance while staying a tiny versioned part of the app rather than a redistribution. User pronunciations are the user's own small metadata stored in settings and appended to a merged copy on the device; they never ship in the APK and are not a redistribution of the lexicon. Treat lexicons as copyleft-adjacent when adding other languages.
    - **Word Highlighting**: `SherpaTtsEngine` times words with the Sherpa-ONNX `ForcedAligner`: it aligns each synthesized sentence against the transcript that produced it and turns the returned word intervals into highlight boundaries. Native word timestamps are still **not** exposed in the Kotlin/JVM bindings as of v2.0.4 (`GeneratedAudio` carries only `samples` and `sampleRate`), and the 2.x lexicon frontend exposes no timings of its own.
        - `SherpaTtsEngine` synthesizes one sentence segment per `generate` call (Sherpa's frontend already runs with `maxNumSentences = 1`, so the audio is unchanged; short sentences are grouped so abbreviations are not read as standalone sentences, and segments longer than `MAX_SEGMENT_CHARS` are split at clause punctuation — a segment reaches playback only after it is fully synthesized, and phones synthesize this voice at roughly 1.5x real time, so an unsplit 350-character sentence used to delay its own first sample by many seconds and was heard as silence after the preceding short paragraph). That gives the aligner one exact audio span and transcript per sentence instead of one long paragraph to align. The boundaries are sent to playback ahead of each segment's audio. Keep `splitIntoSentences` aligned with Sherpa's own sentence terminators. It declines to split at the period of a known abbreviation (`Mr.`, `Dr.`, `etc.`, `e.g.`, `a.m.`, `Fig.`), at a dotted initialism (`U.S.`, `Ph.D.`), at a single capital initial (`J. R. R. Tolkien`), inside an unclosed `(`/`[`, or at a decimal point, and its long-segment split never falls inside parentheses/brackets or inside a token such as `1,000`; without those guards the engine receives fragments such as `…(e.` + `g., a hazard symbol…`. `TtsPlayer` reports estimated real milliseconds (not one second per paragraph) and queues only a bounded look-ahead; see [PLAYBACK_LIFECYCLE.md](PLAYBACK_LIFECYCLE.md#position-mapping) before changing either.
        - **Package**: `ForcedAlignerModels` maps a language to an `fa-models` release archive (English: `english-mfa-v3.1.0.tar.bz2`, ~47 MB) and `ModelRepository.ensureForcedAlignerAvailable(language)` downloads it once into `files/tts_models/forced_aligners/<language>/`, flattening the archive's top-level directory so `ForcedAlignerConfig` opens the directory directly. It is never bundled, is shared by every voice of that language, and is fetched on the first sentence that is actually played — not during engine initialization — so browsing the voice list costs nothing. The English package is the Montreal Forced Aligner `english_mfa` GMM-HMM acoustic model (CC BY 4.0), listed in the licenses screen.
        - **Mapping**: the aligner reports one interval per whitespace token of the transcript that contains a letter or digit; punctuation-only tokens yield no interval and silences are reported as empty intervals. `alignedWordBoundaries` requires the two counts to match, converts seconds to frames relative to the sentence's position in the stream, and clamps any malformed interval so the highlight never moves backwards. On a mismatch (a sentence the acoustic model could not reach) it returns `null`, and the estimate is used instead.
        - `SpeechTextPreparer` rewrites can speak one displayed word as several tokens (`ChatGPT` → `c h a t g p t`, `multimodal` → `multi modal`). Each token maps back into a slice of the original word's character range, so `mergeAdjacentBoundaries` merges touching display ranges into a single highlight that spans the whole word, and every highlight still points at the reader's text rather than the synthesized text. Touching ranges are **not** merged when the character they meet on is a word separator (see `isHighlightSeparatorAt`): an em/en dash becomes `", "` before synthesis, so the token before it ends on the dash while the next token starts on the following letter, and `photograph—annotated` must remain two highlights instead of one spanning both words.
        - **Word edges**: `isHighlightSeparatorAt` treats brackets as separators and quote marks as separators when they wrap a word (`“word”`, `'word'`, `(word)`), while an apostrophe between letters (`don't`, `rock’n’roll`) stays part of the word. `expandToWordRange`, seek snapping, and tap-to-seek all use the same predicate, so the highlight, resume point, and tap target never include the wrapping punctuation. The estimator drops punctuation-only tokens with the same rule.
        - **Fallback**: `estimateWordBoundaries` still runs while the package downloads, for a language without an aligner, and for utterances the aligner cannot align. It tokenizes with the same `spokenTokens` filter as the aligner, so a punctuation-only run such as the `(` and `)` that `SpeechTextNormalizer` separates from a word produces no boundary and the word is highlighted on its own. Playback must never wait for a download, so a failure only degrades accuracy. Opening the model takes ~0.4 s and aligning a sentence takes a few milliseconds on x86-64; both happen inline in the synthesis loop, which already runs one sentence ahead of playback.
    - **Text normalization**: `SpeechTextNormalizer` spells out digits before synthesis because the 2.x lexicons contain no numbers, and anything out of vocabulary is silently skipped by the native library. It handles integers (with separators), decimals, percentages, currency (including a magnitude suffix, so `$500k` → "five hundred thousand dollars" and `$5 million` → "five million dollars"), ordinals, numeric ranges (`1990-2000` → "… to …"), `CVE-2026`-style prefixes, `&`, em/en dashes (turned into a comma so the pause survives), letter/digit identifiers (`v0.1` → "v zero point one"), typographic apostrophes (`I’m` → `I'm`; the lexicon keys contractions with U+0027, and a curly apostrophe makes the native tokenizer split them into `I` + `m`, heard as "I em"), and runs of sentence punctuation (`...`, `?!`, `!!!` → a single mark). Runs matter because the native frontend ends a sentence at every `.`, `!`, `?`, `;` and `:`: an ellipsis normally leaves it synthesizing sentences that contain only punctuation, which the vocoder renders as a click/noise. It also reads four-digit years as years (`1968` → "nineteen sixty-eight", `2017` → "twenty seventeen", `1900` → "nineteen hundred") and their decades (`1990s` → "nineteen nineties", `2000s` → "two thousands", `2010s` → "twenty tens"), and a day-of-month after a month name as an ordinal (`April 23` → "April twenty-third"); currency, percentages, decimals, thousands separators and numbers glued to a unit (`1968px`) keep their cardinal reading. Punctuation the native tokenizer does not strip — `(`, `)`, `[`, `]`, `{`, `}`, `<`, `>`, `"`, `«»`, `“”`, `#`, `/`, `|`, `+`, `=`, `~`, `^`, `*`, `@`, `_`, `$`, `%`, `©`, `°` and similar — is separated from the adjacent letters by a space, because `TokenizeFromLexiconStr` splits only on whitespace and strips only `,` `.` `!` `?` `;` `:`: left attached, `(or` becomes part of the lookup key and the whole word is dropped as OOV. `#3` drops the `#` and keeps the digit expansion ("three"). Abbreviations that contain periods are rewritten before synthesis because the native frontend ends a sentence at every `.`: `e.g.`/`i.e.` become "for example"/"that is", and dotted initialisms are joined (`U.S.` → `US`, `U.K.` → `UK`, `a.m.` → `am`, `Ph.D.` → `PhD`). Single-word abbreviations such as `Mr.` are left alone — `splitIntoSentences` declines to split on them, and their bare form is sometimes missing from the lexicon. URLs are shortened before synthesis to `link to <host>` by `RichTextSpeakable`: scheme, `www.`, port, path, query and fragment are dropped, so both engines announce `https://example.com/a` as "link to example dot com". Email addresses are the exception: `RichTextSpeakable` leaves them in place, and this normalizer reads the whole address (`admin@example.com` → "admin at example dot com", `first.last@example.com` → "first dot last at example dot com") so the local part and the `@` are not lost. If a URL survives that pass (the setting is off, or the string was not recognized), this normalizer reads its structure instead of dropping it — the scheme is spelled and the marks become words (`https://example.com/a?q=1` → "h t t p s colon slash slash example dot com slash a question mark q equals one"), `www` is spelled, and sentence punctuation after the address is left to the normal punctuation path. The ASCII apostrophe is deliberately not separated, since the lexicon keys contractions and possessives with it. Each rewrite keeps a character mapping back to the displayed paragraph: `TtsState.Speaking.start/end` are offsets into the reader's text, not into the synthesized text. `SpeechTextPreparer` then applies the lexicon-aware OOV pass described above, composing its mapping with the normalizer's; the phoneme planner runs per sentence over the same normalized mapping and uses the same source indices. Add normalizer rules together with `SpeechTextNormalizerTest`; the OOV pass is covered by `SpeechTextPreparerTest`, and `LexiconPatcher`/`LexiconIndex` have their own temp-file tests. Keep the mapping invariant (mapped ranges must stay inside the original string).
- **Delegating Engine** (`/tts/common`): A wrapper that delegates to the currently selected engine, allowing for seamless switching at runtime. Both implementations are injected lazily, so selecting one never constructs the other — the on-device engine loads a large ONNX model and indexes the pronunciation lexicon, which must not happen just because the app started.
- **Cloud Providers** (`/tts/cloud`): (Planned) Will handle network-based synthesis (Google Cloud, OpenAI, etc.).

## Voice Metadata

On-device voices are described by a typed `VoiceProfile` on `TtsModel`
(`domain/models/VoiceProfile.kt`), not by free-form prose. The shipped catalog lives in
`data/models/TtsModelCatalog.kt`, so every entry has the same shape and can be checked by tests:

| Field | Meaning |
| --- | --- |
| `quality` | `LOW`, `MEDIUM`, or `HIGH`, matching Piper's low/medium/high quality vocabulary. `UNKNOWN` is the fallback for legacy rows. |
| `gender` | `FEMALE`, `MALE`, `MIXED`, or `UNSPECIFIED`. `MIXED` describes multi-speaker models. |
| `locale` | A BCP-47 tag such as `en-US`. This is the standard source for the displayed accent. |
| `speakerCount` | Number of speakers in the model, minimum 1. Shown as `N voices` when greater than one. |

`TtsModel.language` remains the bare language code (`en`) because `ModelLexicons` and
`SherpaTtsEngine` use it to select a pronunciation lexicon; `voice.locale` is display metadata and
must have the same language, which `TtsModelCatalogTest` asserts. Adding a locale does **not** add
lexicon support.

`locale` describes the model as a whole. A model that spans accents carries only the language tag,
because a region would mislabel part of its speaker list: `kokoro-en-v0_19` ships 7 American and 4
British voices, so its `en` tag renders as "English" rather than "American English". Single-accent
models keep their region (`en-US` → "American English"). Per-speaker accent is not modelled in
`CuratedVoice` because Sherpa exposes only `sid`; add a field there (and a matching `VoiceProfile`
field) before claiming per-voice accents.

The UI renders the profile as one localized line in `ui/screens/VoiceMetadataLabels.kt`
(`quality · accent · gender/voice count`, for example `Low quality · American English · Female`).
Known accents get a dedicated string resource; other locales fall back to the locale's display name.
Never add a free-text description to the catalog: it cannot be translated or validated. Every model
archive ships a `MODEL_CARD` with its dataset license; models are downloaded at runtime and never
bundled, but check that card against the licensing rule in
[CONTRIBUTING.md](CONTRIBUTING.md#licensing) before adding a voice.

Metadata is refreshed from the shipped catalog on startup while installation state (`isDownloaded`,
`progress`, `dataDir`, `lastError`) and the user's selected `speakerId` are preserved. Catalog
entries missing from the database are inserted on startup, so existing installs pick up voices
added in a later release. The `description` column was dropped in database version 19; see
[ARCHITECTURE.md#database-migrations](ARCHITECTURE.md#database-migrations).

## On-Device Voice Tuning

`Settings > Voices` exposes only the knobs the selected model actually consumes. Capabilities and
defaults live in `domain/models/SherpaVoiceSettings.kt`; the UI and the engine both read them, so a
hidden control can never change the sound:

| Control | Field | VITS | Matcha | Kokoro | Kitten | ZipVoice | Pocket | Supertonic |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| Voice / speaker | `GenerationConfig.sid` | multi | multi | 11 | multi | multi | multi | multi |
| Noise Scale | `noiseScale` | ✅ | ✅ | — | — | — | — | — |
| Noise Scale W (advanced) | `noiseScaleW` | ✅ | — | — | — | — | — | — |
| Length Scale | `lengthScale` | ✅ | ✅ | ✅ | ✅ | — | — | — |
| Pause Length (advanced) | `silenceScale` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | — |
| Extra Pause Between Sentences | Narra-level silence | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| CPU Threads (advanced) | `numThreads` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |

- **Per-model values.** `PlaybackSettingsManager` stores overrides under
  `sherpa_voice_<field>:<modelId>` keys and falls back to `TtsModelType.defaultVoiceParams()`
  (VITS noise 0.667, Matcha noise 1.0, length 1.0, pause 0.2, four threads). The legacy global
  `sherpa_noise_scale`/`sherpa_length_scale`/`tts_speaker_id` keys are copied into the selected
  model once by `migrateLegacyVoiceSettings()`.
- **Reloading.** The engine compares `SherpaVoiceParams.renderKeyFor(type)` before rebuilding the
  model. Unsupported values are replaced by their defaults and the non-native values (speaker,
  extra pause) are cleared, so dragging a hidden slider can never trigger a 500 ms engine reload.
  Speaker changes apply on the next `generate` call without reopening the model; `numThreads`,
  `silenceScale`, noise and length require one.
- **`speed` must stay 1.0.** In VITS and Matcha, `GenerationConfig.speed` overrides `lengthScale`
  (`length_scale = 1 / speed`), so exposing it would double-apply pacing. The player's speed button
  time-stretches the finished audio through `AudioTrack` instead.
- **Pause Length is intra-sentence.** Narra calls `generate` once per sentence for highlighting, so
  `silenceScale` only stretches pauses inside a sentence. The actual gap between sentences is the
  separate Narra-level extra pause: `SherpaTtsEngine` appends silence frames after each sentence
  chunk and includes them in `framesGenerated`, keeping word boundaries aligned.
- **Kokoro's silence quirk.** `offline-tts-kokoro-impl.h` substitutes the config `silenceScale` when
  the per-call value is exactly `0.2`. The engine always writes the same value to both
  `OfflineTtsConfig` and `GenerationConfig`, so the substitution is a no-op.
- **Speaker safety.** `currentSpeakerCount` is read from `numSpeakers()` after initialization and
  `sid` is clamped, so a per-model speaker left over from another model cannot index past the end.

## Known Issue: Dropped Out-of-Vocabulary Words (Sherpa-ONNX 2.x)

On-device voices sometimes skip words, or pronounce a contraction oddly. This is not a playback bug:
it is how the lexicon-only text frontend in Sherpa-ONNX 2.x behaves.

### Symptom

The native layer logs the problem and continues without the word:

```
Lexicon matched: 'i' -> 'ˈaɪ'
Lexicon matched: 'told' -> 'tˈoʊld'
OOV word skipped: 'her'
Lexicon matched: 'take' -> 'tˈeɪk'
...
OOV word skipped: 'or'
```

Verified failures with the shared English lexicon and the Piper Amy model:

| Input | What happens |
| --- | --- |
| `I told her to take it or leave it.` | `her` and `or` are missing |
| `The technician seems busy.` | `technician` is missing |
| `John's car is purple.` | spoken as "John" + "ess" |
| `Balaji and Andreessen disagree.` | both names are missing |
| `OpenAI released an LLM.` | `OpenAI` and `LLM` are missing |
| `We use multimodal quantization.` | both words are missing |

The result can change the meaning of a sentence, not just its quality. The same mechanism explains
`I’m` being heard as "I em" before the apostrophe normalization was added: the native tokenizer splits
an OOV token on non-word characters and drops the pieces it cannot find.

### Why it happens

- Sherpa-ONNX 2.x removed the espeak-ng / `piper-phonemize` frontend ([#4055](https://github.com/k2-fsa/sherpa-onnx/pull/4055),
  announced in [#3731](https://github.com/k2-fsa/sherpa-onnx/issues/3731)). The dictionary is now the
  only source of pronunciations.
- There is no native G2P fallback. Upstream's position is: *"We ignore OOVs. You may either add OOV
  entries to `lexicon.txt`, or tokenize the text before feeding it into sherpa-onnx"*
  ([#4139](https://github.com/k2-fsa/sherpa-onnx/issues/4139)). They have declined to ship a built-in
  G2P model.
- The shared `lexicon-en-us.txt` release asset is **not complete**. As of the 2026-10-13 asset
  (168,654 keys) it is missing ordinary words, including:

  `her`, `or`, `per`, `seem`, `technician`, `offence`, `offences`, `defences`, `programmes`,
  `jewellery`, `collectables`, `naturals`, `downloadable`, `scripting`, `runtime`, `motherboard`,
  `tsunami`, `untitled`, `remix`, `inline`, `narrating`, `indistinctly`, `stammering`,
  `meds`, `kiddo`, `aunty`, `fella`.

  British spellings are inconsistently covered: `organise/organised/organises/organising`,
  `customise/customised/customises/customising`, `customisation`, `enquiries`, `offence(s)` and
  `defences` are missing, while `organisation`, `enquiry`, `programme`, `defence`, `auntie`,
  `offense` and `defense` are present. The pattern is a data-generation gap, not a deliberate
  exclusion: `her` is absent while `hers`/`herself` exist, `seem` while `seems`/`seemed` exist, and
  `technician` while `technicians` exists. Names, brands, acronyms, and new/technical terms are OOV
  by nature and cannot be fixed by a complete dictionary alone.

  The asset is a GitHub release artifact rather than a tracked source file. The vocabulary gap is
  tracked upstream in [#4247](https://github.com/k2-fsa/sherpa-onnx/issues/4247) (missing common words,
  and a missing `lexicon-en-gb.txt`).
  [#4350](https://github.com/k2-fsa/sherpa-onnx/pull/4350) (merged 2026-12-01, so it missed v2.0.3)
  adds an English lexicon generator that builds both lexicons from Misaki's word lists with
  `piper_phonemize` pronunciations, preserves the old multiword phrases, and publishes the regenerated
  assets from the `generate-lexicon-en` workflow. v2.0.4 ships that workflow but has **not** published
  new assets: the live `lexicon-en-us.txt` is still the 2026-10-13 file (168,662 lines; `her`, `or`,
  `seem`, `technician`, … still absent) and `lexicon-en-gb.txt` is still a 404. Until the asset
  changes, keep the supplement and the OOV pass. The general behavior is still tracked in
  [#4139](https://github.com/k2-fsa/sherpa-onnx/issues/4139) (open) and the lexicons'
  licensing/source in [#4230](https://github.com/k2-fsa/sherpa-onnx/issues/4230) (open).
  [#4075](https://github.com/k2-fsa/sherpa-onnx/pull/4075) fixed boundary/punctuation handling, not
  vocabulary coverage.

### How Narra mitigates it

See the **Lexicons (2.x)** and **Text normalization** bullets under On-Device AI for the wiring.

- `LexiconSupplement` adds the highest-impact common-word holes. Each pronunciation is copied from a
  related entry that the same downloaded lexicon already contains (`or` from `ore`, `per` from
  `purr`, `seem` from `seam`, `technician` from `technicians`, British `-ise` forms from `-ize`
  forms, `enquiries` from `enquiry`). `LexiconPatcher` merges it into `lexicon-en-us.narra.txt`
  without modifying the download.
- `LexiconIndex` + `SpeechTextPreparer` rewrite the remaining words the native engine would drop:
  possessives keep the known singular (the phoneme path appends the real /s/, /z/ or /ɪz/), plurals
  use a known singular before any compound split, PascalCase/camelCase compounds split at their case
  boundaries, and hyphen compounds, acronyms and derived words are decomposed or spelled.
  `SpeechTextNormalizer` additionally separates punctuation the native tokenizer cannot strip (`(`,
  `)`, quotes, brackets, `#`, `/`, ...) from the words around it, so a
  known word is never hidden inside a larger OOV token. This keeps every word audible while
  preserving the character mapping used by per-word highlighting.
- `EnglishLtsGraphemeToPhoneme` provides a dictionary-independent pronunciation for the words left
  over. It runs the BSD-licensed CMU6 letter-to-sound rules and maps their ARPAbet output through
  `ArpabetToIpa`, so the result uses the same phone inventory as the downloaded lexicon. The
  `PhonemePlanner` uses dictionary phones for known words and phrases and LTS only for the roots no
  dictionary covers; spelling remains the last resort. The engine passes the result through
  `GenerationConfig.phonemeCodepoints` for sentences that need it, so the word is no longer spelled
  out.
- The fallback is deliberately conservative: words longer than 40 characters and non-ASCII words that
  cannot be ASCII-folded are left alone, and components of multi-word lexicon entries are treated as
  known (a word that only exists inside a phrase is therefore not rewritten when it appears alone).
- Custom pronunciations let the user override the dictionary for a specific word or phrase: the entry
  is appended last, after the base and the built-in supplement, so it also fixes words the dictionary
  already contains. See [Custom pronunciations](#custom-pronunciations).

### Limitations and trade-offs

- **Names are pronounced by LTS, not guaranteed correct.** A model that accepts pre-phonemized input
  no longer spells an OOV name; it says what the CMU6 rules produce (`Balaji` → roughly
  "bal-ah-jee"). Irregular brands and names can still be wrong (`Kubernetes` is a useful stress
  test). Custom pronunciations override the result (see below).
- **Decomposition can be semantically odd.** An OOV word that splits into two known words may be read
  as those words (`wokeness` -> "woke ness" is useful; the classic `therapist` failure mode is
  possible for a genuinely unknown word). Keep an eye on this when adding words.
- **Some model/language combinations still spell.** ZipVoice ignores `phoneme_codepoints`, and the
  bundled rules are English-only; those keep the text/spelling path. Adding another language needs a
  language-specific G2P or pre-phonemized source, not this table.
- **English only.** The rewrite and LTS rules are English-specific; another language needs its own
  strategy rather than letter-by-letter spelling.
- **Index cost.** Loading the membership index takes roughly 100–150 ms on desktop-class hardware and
  runs once per engine initialization on `Dispatchers.IO`. `LexiconIndex` caches the built index for
  the file it came from, keyed on path + size + last-modified time, so a voice-tuning slider that
  reopens the engine does not re-read and re-hash the 6 MB lexicon; a regenerated `.narra.txt` has a
  new mtime and reloads. Key normalization skips both NFC passes for ASCII lines (>99% of the file).
  The pre-phonemized path adds `LexiconPronunciations`, which keeps a sorted hash table plus a compact
  UTF-8 phone pool (roughly 5–8 MB for the current 168k-word lexicon) and has the same
  path/size/mtime cache; it is built only for models and languages that can use the phoneme path. A
  JVM smoke test over the 327k regenerated lexicon (index + pronunciation table + phone inventory)
  took about 1.2 seconds; both loads run on `Dispatchers.IO` during initialization, not during
  playback.

### Letter-to-sound rules and pre-phonemized synthesis (G2P)

`EnglishLtsGraphemeToPhoneme` is the first implementation of the `GraphemeToPhoneme` interface. It
parses `app/src/main/resources/com/mienaiknife/narra/tts/ondevice/lts-en-us.txt`, the unmodified
CMU6 letter-to-sound decision tree from FreeTTS (261 KB, 13,100 states, BSD-style; provenance and the
SHA-256 are in [ASSETS.md](ASSETS.md#letter-to-sound-rules)). The rules emit ARPAbet, which
`ArpabetToIpa` maps onto the shared lexicon's IPA inventory; the only non-ARPAbet symbol, `ax`, maps
to `AH0` (`ə`).

The synthesis path is:

1. `SherpaTtsEngine` normalizes the paragraph once, then processes one sentence at a time so the
   source mapping for highlighting stays exact.
2. `PhonemePlanner` resolves the sentence from `LexiconPronunciations`. If every word and phrase is
   covered, it returns `null` and the sentence keeps the native lexicon path unchanged.
3. Otherwise it builds phones for the whole sentence: known words and longest-match phrases from the
   merged lexicon, possessive and plural suffixes computed from the stem's final phone (/s/, /z/ or
   /ɪz/; a known contraction such as `it's` keeps its dictionary entry), the hyphen/acronym rules,
   LTS for unknown roots, and letter-by-letter spelling only if LTS cannot produce anything. An
   accented OOV spelling is ASCII-folded before LTS (`d'Opéra` → `dopera`): the rules only cover
   `a`-`z`, and rejecting one token would abandon the whole sentence plan, sending every other OOV
   word in it to spelling. The plan keeps the native codepoint layout: a word's phones are
   concatenated with no separator and exactly one space separates words. Piper's `tokens.txt` contains a real space symbol, so a space between every
   phone would be turned into a word-boundary token for the whole sentence and make it sound wrong.
4. `ModelPhoneInventory` filters the phones against the selected model's `tokens.txt`. A phone the
   model does not know falls back to the text path rather than synthesizing a distorted word.
5. The engine calls `generateWithConfigAndCallback("", genConfig.copy(phonemeCodepoints = …))`. If
   the native model returns no audio, the sentence is retried on the text/spelling path.

The intended order is dictionary first, then a generated plural/possessive suffix, then
decomposition/inflection logic, then LTS, then spelling. LTS is a plausibility fallback, not a
correctness guarantee: names and brands often have an irregular pronunciation the rules cannot
know, and `Kubernetes` is a useful stress test.
Custom pronunciations remain the authoritative override; they live in the merged lexicon, so
`LexiconPronunciations` picks them up last-wins without special handling.

Model support: VITS (Piper/icefall/coqui families), Matcha, Kokoro and Kitten accept
`GenerationConfig.phonemeCodepoints`. ZipVoice explicitly ignores it, and Pocket/Supertonic have
their own character frontends and no lexicon, so those keep the text path. The bundled LTS table is
English-only, so other languages skip the planner even if their model type would support it.

Highlighting still comes from the sentence transcript. The forced aligner may not know an OOV word
and can fail on a phoneme sentence; `estimateWordBoundaries` then distributes the highlight by
character weight, exactly as it does while the aligner package downloads. A sentence that uses the
native text path keeps exact alignment.

Cost: `LexiconPronunciations` reads the merged file once in the engine, reusing the sorted hashes
already built by `LexiconIndex`; a caller without an index needs one extra pass to collect them. It
keeps a compact phone pool of roughly 5–8 MB for the current 168k-word lexicon and caches by path +
size + mtime. The LTS table is parsed once when the planner is built. Both happen on
`Dispatchers.IO` during engine initialization, not during playback.

### Custom pronunciations

The built-in supplement covers confirmed common-word holes, but names, brands, acronyms and new
technical terms are open-ended. Users can add their own word/phrase → pronunciation entries under
**Settings > Voices > Custom pronunciations**. The feature applies to on-device (Sherpa-ONNX) voices
only; Android's native TTS keeps its own voice/pronunciation controls.

- **Storage and precedence.** Entries live in the settings DataStore, not in the downloaded lexicon, as JSON version 2 with the canonical `ipa`, the original `input`, and the chosen `notation`. Version 1 documents that stored only ARPAbet are migrated to canonical IPA when decoded. Entries are appended when the merged copy is written: base → built-in `LexiconSupplement` (missing keys only) → user entries (last). Sherpa-ONNX 2.0.4's `ParseLexiconFile` assigns `lexicon_[key] = ...`, so the last duplicate key wins and a user entry overrides both the base and the supplement. That is how a word the dictionary already contains can be corrected without touching the base.
- **Input notations.** The editor offers a dropdown with two choices:
  - **ARPAbet - American English** converts through `ArpabetToIpa`: space-separated symbols with an optional stress digit (`Narra` → `N AA1 R AH0`). Stress `1` is primary, `2` secondary, and `0` or no digit is unstressed; consonants take no digit. It is labelled American English because ARPAbet cannot express British vowel distinctions.
  - **X-SAMPA** converts through `XsampaToIpa`, restricted to the English X-SAMPA symbol set: compact phones (spaces and syllable dots are ignored), `"` and `%` stress before the vowel they stress, `:` after a vowel for length, and `` ` `` for rhoticity (`"nA:r\@` → `n ˈ ɑː ɹ ə`, `"wO:t@` → `w ˈ ɔː t ə`). Diphthongs are vowel sequences (`eI`, `aI`, `aU`, `OI`, `@U`, `I@`), affricates are `tS`/`dZ`, and `r\` or plain `r` map to `ɹ`. Rhotic vowels follow the lexicon inventory (`@`` → `ɚ`, `3`` → `ɜː`, and `3`/`3:` → `ɜː`). The mapping is not full X-SAMPA: symbols outside the English set (`2`, `6`, `x`, diacritics, clicks, etc.) are rejected. Both notations output the same space-separated IPA phone convention used by the shared lexicon and models; saving stores that IPA so future converter changes do not rewrite existing entries.
- **Validation.** The word is NFC-normalized, lowercased and whitespace-collapsed, and may contain only letters, spaces, apostrophes and hyphens (typographic apostrophes are folded to `'`). Digits and sentence punctuation are rejected because `SpeechTextNormalizer` expands or replaces them before synthesis, so such a key could never match. Multi-word phrases are supported through the native longest-match lookup. A word is capped at 80 characters and a pronunciation at 128 symbols. Errors are notation-specific (unknown symbol, stress on a consonant in ARPAbet, stress without a following vowel in X-SAMPA).
- **Revision and reload.** The merged copy's leading marker records a revision built from the user entries and the converter versions (`ArpabetToIpa.VERSION`, `XsampaToIpa.VERSION`, alongside the supplement version), so adding, editing or deleting an entry regenerates `lexicon-en-us.narra.txt` and triggers a Sherpa engine reload. The downloaded base is never modified and stays the recoverable fallback.
- **Reload safety.** `SherpaTtsEngine` serializes every `generateWithConfigAndCallback` call and `OfflineTts.release()` on `nativeEngineLock`, after first bumping the session id so the generation callback returns 0 at its next chunk. Freeing the engine while a native generate is in flight aborts the process inside ONNX Runtime (`pthread_mutex_lock called on a destroyed mutex`). The pronunciation preview also waits for a save/delete-triggered reload to start and finish before speaking; audio requested during the rebuild is discarded when the native engine is recreated.
- **Limitations.** X-SAMPA covers English sounds, not arbitrary IPA, and custom pronunciations remain on-device (Sherpa-ONNX) only. ARPAbet entries are American English phone choices; an ARPAbet entry applied to a British voice is pronounced with the selected British voice using those American phones. Future en-GB models may lack some of those phones in their `tokens.txt`, so compatibility is best-effort until the en-GB lexicon work lands. Entries are language-scoped (`en`) and apply to every English voice; per-accent pronunciations are deferred. Entries match exact normalized word forms, so possessives and inflections fall back to the existing stem/spelling behavior and need their own entries if they should sound the same; saving an entry interrupts current playback because the engine reopens; the list lives in settings and is not part of the manual database export JSON.

### Maintaining the supplement

1. Verify the word is really missing from the live
   `https://github.com/k2-fsa/sherpa-onnx/releases/download/tts-models/lexicon-en-us.txt`, and check
   its case variants. Do not add a word that is already covered.
2. Derive the phones from a related entry in that same file; do not invent IPA. Add the entry to
   `LexiconSupplement.english`.
3. Bump `LexiconSupplement.VERSION` so existing installs regenerate `lexicon-en-us.narra.txt`.
4. Run `LexiconSupplementTest`, `LexiconPatcherTest` and `SpeechTextPreparerTest`; then run
   `./scripts/local-ci.sh --no-paparazzi`.
5. If upstream later fixes the asset, the merge deduplicates and the supplement entry becomes a
   no-op; remove it when it is no longer needed.

Once the `generate-lexicon-en` workflow publishes
[#4350](https://github.com/k2-fsa/sherpa-onnx/pull/4350) to the `tts-models` release (v2.0.4 ships the
workflow, but the assets are still the 2026-10-13 files), re-download the live `lexicon-en-us.txt`,
re-run the audit above, and prune every key the new asset now covers (bump
`LexiconSupplement.VERSION`). Also recheck `SpeechTextPreparerTest` fixtures that assume a word is
OOV, and decide separately whether to add `en-GB` to `ModelLexicons`, since the generator also
produces an `en-gb` lexicon Narra does not support yet.

### Diagnosing a missing word

The engine config enables Sherpa's debug logging in debug builds only (`OfflineTtsModelConfig.debug`
follows `ApplicationInfo.FLAG_DEBUGGABLE`), so Logcat shows the native decisions while developing:

```bash
adb logcat | grep -E "Lexicon matched|OOV word skipped|LogMatched|Phoneme fallback|Phoneme synthesis"
```

- `Phoneme fallback: <sentence>` is logged in debug builds when the planner found an OOV word and
  switched the sentence to pre-phonemized input. `Phoneme synthesis returned no audio` means the
  native model rejected that input; the engine fell back to the text path for the sentence.

- `OOV word skipped: 'word'` means the native frontend dropped the word. If the sentence is on the
  phoneme path, check why the planner fell back: the model type may not accept `phoneme_codepoints`
  (ZipVoice), the language may be non-English, `tokens.txt` may lack one of the generated phones, or
  the phoneme call may have returned no audio and triggered the text retry. Otherwise, check the
  merged file (`files/tts_models/lexicons/lexicon-en-us.narra.txt`) and the preparer's output. If the
  word should be common, add it to the supplement; if it is a name, brand, or new term, add a custom
  pronunciation under **Settings > Voices > Custom pronunciations**. The OOV fallback only applies
  to words the user has not overridden.
- `Lexicon matched: 'word'` means the native frontend found it; any remaining problem is not
  vocabulary coverage (check apostrophes, punctuation, or the model itself).
- `SpeechTextPreparer` and `PhonemePlanner` are pure Kotlin; reproduce a rewrite with a
  `LexiconIndex.fromWords(...)` fixture in `SpeechTextPreparerTest`, or a plan with a temp lexicon
  fixture in `PhonemePlannerTest`, instead of rebuilding the app.

Do **not** fix a missing word by bundling the 6 MB lexicon or reintroducing espeak-ng. Keep the base
downloadable, keep the supplement small and versioned, and keep the OOV pass in front of synthesis.

## Adding a New Engine

To add a new provider (e.g., a self-hosted Piper API), follow these steps:

### 1. Define the Implementation
Create a new class implementing `TtsEngine`.

```kotlin
class MyNewTtsEngine @Inject constructor(
    private val context: Context
) : TtsEngine {
    override val state: StateFlow<TtsState> = _state.asStateFlow()

    override fun speak(text: String, utteranceId: String) {
        // Stop current and speak new text
    }

    override fun enqueue(text: String, utteranceId: String) {
        // Add to queue
    }

    override fun stop() {
        // Stop playback and clear queue
    }

    override fun setPlaybackSpeed(speed: Float) {
        // Adjust speed
    }

    override fun setAudioAttributes(usage: Int, contentType: Int) {
        // Store audio attributes for the underlying player
    }

    override fun setVolume(volume: Float) {
        // Adjust output volume (0.0f to 1.0f)
    }

    override fun release() {
        // Cleanup
    }
}
```

### 2. Update the Hilt Module
If you want the new engine to be selectable, it must be provided via a Hilt module. Narra binds `DelegatingTtsEngine` as the single `TtsEngine`; it delegates to the engine currently selected by the user, so the new engine is wired up inside the delegating engine (or via a `@Named` binding) rather than bound directly.

### 3. Handle Configuration
If the engine requires an API key or a Base URL (common for self-hosted or cloud), ensure these are fetched from a settings manager (for example, `PlaybackSettingsManager`) or `local.properties` rather than being hardcoded.

## Best Practices
- **Handle Interruption**: Ensure that if `speak` is called while another synthesis is active, the previous one is gracefully cancelled.
- **Error Handling**: Report engine-specific failures through the domain-level `TtsState.Error` (optionally with a `TtsErrorReason`) so the UI can show consistent messages.
- **Don't Block**: Always perform heavy computation or network requests on the appropriate `CoroutineDispatcher` (usually `Dispatchers.IO`).
