# Roadmap

This is a living document, not a commitment. Priorities may change based on user feedback and
contributor availability. It is authoritative for what is in and out of scope; see
[AGENTS.md](AGENTS.md) for how AI agents and contributors should operate within that scope.

## F-Droid Distribution

The goal is inclusion in the official F-Droid main repository. F-Droid builds every app from
source on its own build server and only accepts FLOSS dependencies and assets, so the work below
comes before any submission. See the
[inclusion policy](https://f-droid.org/en/docs/Inclusion_Policy/) and the
[submission guide](https://f-droid.org/en/docs/Submitting_to_F-Droid_Quick_Start_Guide/).

Repository changes:

- [x] Replace the Google favicon fallback (`UrlUtils.faviconUrl` and its call sites in Home, Feeds,
      Queue, and MiniPlayer). Sending feed and article URLs to a third-party favicon service is a
      privacy leak and a likely `Tracking` anti-feature; use the site's own favicon or a locally
      generated letter avatar instead.
- [x] Send the source origin (or no `Referer`) instead of `https://www.google.com/` in
      `WebDataSourceImpl`.
- [x] Move the version into a committed `version.properties` (`versionCode` and `versionName`) and
      read it from `app/build.gradle.kts`, so F-Droid can extract it from tags with
      `UpdateCheckData`. Validate the file against the tag in `.github/workflows/release.yml` and
      update `docs/RELEASING.md`.
- [x] Replace the Chequered Ink chime sounds in `res/raw` with generated in-repo audio (CC0/
      Apache 2.0, no third-party samples); provenance in [docs/ASSETS.md](docs/ASSETS.md).
- [x] Ship the non-code asset licenses: SIL OFL 1.1 for OpenDyslexic 3 and LGPL for
      `epublib-core` (the jar contains no license file), surfaced from the in-app licenses screen.
- [x] Add store metadata under `fastlane/metadata/android/en-US/`: title, short and full
      descriptions, a 512×512 icon, phone screenshots, and a changelog per version code.
- [ ] Tune the release build for F-Droid's build VMs: lower the Gradle heap, and decide whether
      `lint.checkReleaseBuilds` stays enabled for release assembly.
- [ ] Tag a release containing the changes above.

Submission:

- [ ] Write the `fdroiddata` recipe (`metadata/com.mienaiknife.narra.yml`) and validate it in the
      official buildserver container with `fdroid readmeta`, `fdroid rewritemeta`, `fdroid lint`,
      and `fdroid build`.
- [ ] Open a `New App` merge request against `fdroiddata`.
- [ ] Answer reviewer questions and keep the recipe current: JitPack prebuilt AAR for Sherpa-ONNX,
      Maven Central SQLCipher, LGPL Epublib, and runtime model/lexicon downloads with explicit user
      consent.
- [ ] After inclusion, add the F-Droid link to `README.md` and document the signing-key migration
      for users coming from GitHub release APKs.

Open decisions:

- **Signing:** use F-Droid's key (simple, but existing users must back up, uninstall, and reinstall)
  or pursue reproducible builds with `Binaries`/`AllowedAPKSigningKeys` (keeps the upstream key,
  significantly more work).
- **ABI split:** ship one ~70 MB universal APK or add per-ABI flavors so F-Droid serves smaller
  arm64-v8a and armeabi-v7a builds.

## On-Device Voices (Sherpa-ONNX)

The engine already builds configs for VITS/Piper, Matcha, Kokoro, Kitten, ZipVoice, Pocket, and
Supertonic; what limits the catalog is pronunciation data, not engine code. Sherpa-ONNX 2.x has no
phonemizer, so every on-device model needs a lexicon, and the lexicon is selected per model (or per
speaker, for a model that spans accents) and downloaded at runtime alongside the model files.

Coverage rules:

- Source lexicons only from permissively licensed dictionaries (CC BY 4.0, MIT, BSD, public domain)
  or from Sherpa-ONNX's own release assets. Do not generate data with espeak-ng: its GPL data was
  deliberately removed from Sherpa-ONNX 2.x, and a lexicon that Narra generated and hosted would
  make the project the distributor of GPL-derived data.
- Never bundle a model or lexicon in the APK; download on demand and keep the user's consent
  explicit. Attribution for a sourced dictionary travels with its downloaded asset and the docs.
- A voice is added only when a lexicon covering it exists; models without one fail loudly
  (`TtsState.Error`) instead of playing silence.

Planned:

- [x] Use the bundled BSD-licensed CMU6 letter-to-sound rules for words no dictionary covers, by
      passing pre-phonemized input (`GenerationConfig.phonemeCodepoints`) for sentences with OOV
      words. `PhonemePlanner` keeps the lexicon path for fully known sentences, filters generated
      phones against the model's `tokens.txt`, and retries the text path if the native model returns
      no audio; spelling remains the fallback for ZipVoice and non-English models.
- [ ] Select the lexicon by locale rather than bare language: `en-US` uses
      `lexicon-en-us.txt`, `en-GB` uses `lexicon-en-gb.txt`, and other English locales fall back to
      `en-US`.
- [ ] British Piper voices (`vits-piper-en_GB-alba/alan/cori/jenny_dioco/northern_english_male`)
      backed by an en-GB lexicon built from the CC BY 4.0
      [MFA English (UK) dictionary](https://github.com/MontrealCorpusTools/mfa-models) (46k words,
      MFA phone set mapped to the Piper token inventory).
- [ ] Per-speaker accent for Kokoro: assign every curated voice its accent from upstream's sid map
      (`kokoro-en-v0_19` sids 0-6 are American, 7-10 British), choose the lexicon from the selected
      speaker, and download the GB lexicon lazily. Needs a v0.19-compatible GB lexicon, because
      upstream's `lexicon-gb-en.txt` targets Kokoro v1.1 and uses symbols v0.19 lacks.
- [ ] Correct the curated Kokoro voice table against upstream. Several rows are wrong today
      (sid 5 is `am_adam`, sid 7 is `bf_emma`, sid 9 is `bm_george`), which mislabels the picker
      and blocks per-speaker accents.
- [ ] Ask upstream for standalone per-accent lexicon assets (`lexicon-en-gb.txt` and a Kokoro GB
      lexicon) so Narra can keep downloading them from Sherpa-ONNX instead of hosting derived
      files.
- [ ] Add more English Piper voices once each archive's `MODEL_CARD` license is checked, then extend
      the same catalog and lexicon work to other languages and model families as sources become
      available.

Open decisions:

- **En-GB stress:** the MFA dictionary carries no stress marks. Ship it without stress, or copy
  stress from BSD-licensed CMUDict for shared words and synthesize the remainder.
- **Kokoro accents:** one model with a lexicon per speaker (recommended: 80 MB once plus ~6 MB per
  accent) versus separate American/British catalog entries that duplicate the 80 MB model download.
- **Hosting:** prefer an upstream Sherpa-ONNX asset; otherwise publish a derived en-GB lexicon from
  a Narra release with CC BY 4.0 attribution and a reproducible generator script.
- **Kokoro version:** stay on `kokoro-en-v0_19` (80 MB, 11 English speakers) for now. The
  multi-language `kokoro-multi-lang-v1_0`/`v1_1` packages (~350-365 MB compressed) add voices and
  languages but not English quality, need `lang`/`dictDir` wiring plus per-language lexicons, and
  would replace or duplicate the current download; revisit when on-device languages expand.

## Planned

- PDF file importing and parsing
- Self-hosted AI TTS server support (for example, Kokoro, Coqui, or Piper via a local API)
- Additional cloud AI TTS providers
- Builds for other platforms (desktop and iOS, via Kotlin Multiplatform or a separate app)
- Optional sync via a self-hosted, user-controlled server (for example, a
  Nextcloud/gpodder-compatible API) — no first-party accounts
- Automatic readability/reader-mode heuristic improvements
- Importing articles by scanning photos
- User-customizable color themes
- Support for more languages and accents for on-device voices (see
  [On-Device Voices](#on-device-voices-sherpa-onnx))

## Non-goals

- Requiring a first-party account or any server operated by this project
- Bundling large AI TTS model files or pronunciation lexicons in the APK
- Generating or self-hosting GPL-derived pronunciation data (for example espeak-ng lexicons);
  lexicons come from upstream release assets or permissively licensed dictionaries
- Proprietary or license-incompatible dependencies
