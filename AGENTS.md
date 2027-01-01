# AGENTS.md

This file is the operating manual for AI agents working on Narra. It keeps the
must-not-break rules inline and links to the authoritative documents for detail. For a
human-facing overview, start with [README.md](README.md) and [CONTRIBUTING.md](docs/CONTRIBUTING.md).

## Project Overview
Narra is an open source Android app that converts text from RSS feeds, imported EPUB files, and
saved web articles into audio using text-to-speech (TTS), delivered in a podcast-like listening
experience. The MVP targets native Android, with planned expansion to other platforms and features
over time. See [README.md](README.md) for the full description.

## Scope
[ROADMAP.md](ROADMAP.md) is authoritative for what is in and out of scope. Do not implement
**Planned** or **Non-goals** items unless the user explicitly asks.

## Critical Invariants
These rules are load-bearing. Keep them in mind on every task, and read the linked document before
changing the relevant area.

- **Clean Architecture layering**: UI → ViewModel → Repository → Data sources. ViewModels stay free
  of Android framework dependencies. See [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
- **Read the design language before changing the GUI**: every Compose screen, shared component,
  theme token, Glance widget, `@Preview`, or screenshot test must follow
  [docs/DESIGN.md](docs/DESIGN.md). It is the source of truth for the palette, typography, spacing,
  component patterns, accessibility rules, and preview/Paparazzi conventions. Do not invent a new
  visual pattern without updating that document in the same change.
- **TTS engines are interchangeable** behind the `TtsEngine` interface. New providers (cloud or
  self-hosted) are separate modules configured by base URL + API key. See
  [docs/TTS_ENGINES.md](docs/TTS_ENGINES.md).
- **Database schema changes are mandatory migrations**: bump the version in `AppDatabase.kt`, add a
  `Migration` in `DatabaseModule.kt`, update indices, and add a migration test. Missing migrations
  crash existing installs. See
  [docs/ARCHITECTURE.md#database-migrations](docs/ARCHITECTURE.md#database-migrations) and
  [docs/CONTRIBUTING.md#database-changes](docs/CONTRIBUTING.md#database-changes).
- **Database encryption**: the Room database is SQLCipher-encrypted; the key lives in the Android
  Keystore. If it cannot be opened with the current passphrase, `DatabaseModule` backs up the
  existing file (`.bak_<timestamp>`) and recreates the database. See
  [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
- **Playback state contract**: `TtsPlayer` MUST report `STATE_IDLE` whenever `getState()` exposes a
  `PlaybackException`. Audio must never play without `PlaybackService` running, because the service
  owns the `MediaSession`; `PlaybackManager` starts it whenever `playWhenReady` becomes true.
  Samsung devices require the `MediaButtonReceiver`/session-extras workarounds, and widgets must use
  direct `Intent` signals (e.g. `ACTION_TOGGLE`) to `PlaybackService`, never `MediaController`. See
  [docs/PLAYBACK_LIFECYCLE.md](docs/PLAYBACK_LIFECYCLE.md) and
  [docs/samsung-media-session-fixes.md](docs/samsung-media-session-fixes.md).
- **Content normalization**: RSS, EPUB, and web content flow through the specialized repositories
  (`ArticleRepository`, `FeedRepository`, `ImportExportRepository`) into the common `Article` model;
  always persist the source URL for saved web articles. See
  [docs/CONTENT_PARSING.md](docs/CONTENT_PARSING.md).
- **On-device models and large lexicons are downloaded, never bundled**: Sherpa-ONNX models and the
  per-language 2.x lexicons are large and fetched at runtime. `ModelRepository` owns
  download/storage/selection and is separate from `TtsEngine`. Only a small, versioned English
  pronunciation supplement (`LexiconSupplement`) ships in the app; it is hand-derived from entries
  in the downloaded lexicon, merged into a patched copy at runtime, and the downloaded base stays
  recoverable. User pronunciations are a separate, small, user-owned layer appended after the
  built-in supplement; the downloaded base is never modified and user entries win by last-wins. The
  editor accepts American English ARPAbet or English X-SAMPA and stores canonical IPA; entries are
  language-scoped with per-accent pronunciations deferred. The
  2.x frontend silently drops words the lexicon lacks, so the OOV pass
  (`SpeechTextPreparer` + `LexiconIndex`) must stay in front of synthesis to keep unknown words
  audible. For models that accept `GenerationConfig.phonemeCodepoints`, `PhonemePlanner` resolves
  known words and phrases from the merged lexicon and calls `EnglishLtsGraphemeToPhoneme` for the
  rest; letter spelling remains the fallback for ZipVoice, non-English models, and any phone the
  model's `tokens.txt` lacks. A model whose language has no sourced lexicon must fail loudly
  (`TtsState.Error`), never play silence. See
  [docs/TTS_ENGINES.md](docs/TTS_ENGINES.md#known-issue-dropped-out-of-vocabulary-words-sherpa-onnx-2x).
- **Sherpa-ONNX word highlighting**: native timestamps exist in the C++ core (v1.13.4+) but are not
  exposed in the Java/JNI bindings as of v2.0.4, so `SherpaTtsEngine` times words with the Kaldi
  HMM/GMM `ForcedAligner` (audio + transcript → word intervals) on each per-sentence `generate`
  output. Its model package (`english-mfa-v3.1.0`, CC BY 4.0) is a `ModelRepository`-managed runtime
  download (`ensureForcedAlignerAvailable`, `files/tts_models/forced_aligners/<language>/`), never
  bundled, and is attributed in the licenses screen. `estimateWordBoundaries` is only the fallback
  while that package downloads, for a language without one, or when an utterance cannot be aligned —
  keep it working. Do not reintroduce paragraph-wide heuristics, and do not construct a
  `ForcedAligner` without first checking `ForcedAlignerModels.requiredFiles`: a missing model file
  makes the native library call `abort()`. See [docs/TTS_ENGINES.md](docs/TTS_ENGINES.md).
- **Licensing & secrets**: all dependencies must be Apache 2.0/MIT/LGPL-compatible (flag copyleft).
  Never commit API keys or secrets. This project will never require a first-party account or a
  project-operated server. See [docs/CONTRIBUTING.md](docs/CONTRIBUTING.md),
  [SECURITY.md](SECURITY.md), and [ROADMAP.md#non-goals](ROADMAP.md#non-goals).
- **CI must pass**: every change must pass the checks in `.github/workflows/ci.yml`. A failing style
  check blocks the whole pipeline, so run the checks locally (below) before declaring work complete.
- **Dependency toolchain versions move together**: Kotlin, KSP, Hilt (Dagger), AGP, Android Lint,
  `compileSdk`, and the Compose BOM are compatibility-coupled. A newer Kotlin emits metadata that
  older Hilt/KSP cannot read, and newer androidx libraries can require a higher `compileSdk`. Update
  the set together and never merge a toolchain Dependabot group until CI passes against current
  `main`. See [docs/CONTRIBUTING.md#dependency-updates](docs/CONTRIBUTING.md#dependency-updates).

## Writing Warning-Free Code
Android Studio warnings are defects: fix them instead of shipping them. CI only fails on lint
**errors** (`app/build.gradle.kts` sets `lint.abortOnError = true`; `warningsAsErrors` is off), so a
warning that is not checked here will slip through. Before writing or reviewing code, avoid these
common patterns (each links to the class of Android Lint / Kotlin compiler warning it triggers):

- **Unused declarations**: delete unused imports, parameters, local variables, and resources.
  `UnusedResources` covers `strings.xml`/drawables too.
- **Redundant API-level guards**: do not check `Build.VERSION.SDK_INT` for levels below `minSdk`
  (24) — the check can never be false (`ObsoleteSdkInt`).
- **Wake locks**: pass a timeout to `PowerManager.WakeLock.acquire(...)` (`WakelockTimeout`).
- **Hardcoded user-facing values**: use `stringResource`/`getString` (and `<plurals>` for counts),
  `dimens.xml`, and theme/color resources — never inline literals in layouts or composables
  (`HardcodedText`, `PluralsCandidate`).
- **Kotlin compiler warnings**: avoid unnecessary non-null assertions (`!!`), unchecked casts,
  deprecated APIs, redundant qualifiers / `else` branches, non-exhaustive `when`, and unused
  `suspend`/lambda parameters. Prefer safe calls, `requireNotNull` with a message, and exhaustive
  `sealed` handling.
- **Coroutines and Context**: no `GlobalScope`; scope work to the lifecycle/ViewModel; never retain
  an `Activity`/`Context` in a longer-lived object.
- **Localization**: keep every user-visible string in resources; mark intentionally-untranslated
  strings with `translatable="false"` rather than leaving lint to guess.

Do **not** silence a warning with `@Suppress`/`//noinspection` unless the suppression is
unavoidable and the reason is documented in a comment on the same declaration.

## Definition of Done
Before you report a task as finished, run these locally and fix every failure:

```bash
./scripts/local-ci.sh  # Or ./scripts/local-ci.sh --low-mem if needed
```

For manual control:
```bash
./gradlew spotlessApply        # auto-fix ktlint formatting and add Apache 2.0 headers
./gradlew spotlessCheck lintDebug
./gradlew testDebugUnitTest -PskipPaparazzi # Skips memory-heavy screenshot tests
```

`spotlessApply` is the fast path to avoiding style failures; `spotlessCheck` is what CI runs. Because
`lintDebug` only fails on errors, also open `app/build/reports/lint-results-debug.txt` and confirm
your change adds **zero new warnings**; fix any warning in code you touched (see
[Writing Warning-Free Code](#writing-warning-free-code)). For schema, Compose, or UI changes also run
`./gradlew verifyPaparazziDebug` and the instrumentation tests.

**`connectedDebugAndroidTest` deletes app data.** Gradle installs both APKs and uninstalls them when
the run finishes, wiping the app's databases, settings, and downloaded files even when every test
passes. Run it only against an emulator, and pin the serial so it cannot fall through to a connected
phone:

```bash
adb devices -l
ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest
```

Never run it on a device that holds real feeds, queue items, or playback progress. If only a
physical device is available, export a backup first (Settings → Downloads & Data → Export database),
treat the device data as disposable, and get the user's explicit approval. See
[docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md#instrumented-tests).

`.github/workflows/ci.yml` gates merges on
`spotlessCheck`, `lintDebug`, `testDebugUnitTest`, `testReleaseUnitTest`, `verifyPaparazziDebug`,
`jacocoTestReport`, `connectedDebugAndroidTest`, and the release builds. Do not consider a task done
while any of them fail. See [docs/TESTING_GUIDE.md](docs/TESTING_GUIDE.md#cicd).

## Android Tooling (Android CLI)
Android CLI (`android`) is optional, per-developer tooling that exposes official Android tools to
agents. When it is installed, prefer it over ad-hoc shell commands where it applies. Machine-specific
paths (the `android` binary and any agent skills directory) belong in the uncommitted
`local.properties`, never in this file or the build.

- **Authoritative docs**: `android docs search "<query>"` then `android docs fetch kb://...` for
  current Android guidance instead of relying on training data.
- **Semantic code navigation**: `android studio find-declaration|find-usages|analyze-file` resolve
  symbols and run the IDE's inspections; prefer these over `grep` for symbol work. They require a
  running Android Studio (Quail 2+) with Gemini enabled and signed in.
- **UI verification**: `android studio render-compose-preview --print-semantics` renders a `@Preview`
  to an image plus its semantics tree.
- **Dependency versions**: `android studio version-lookup <artifact|keyword>` checks repositories
  such as Google Maven for the latest releases.
- **Devices**: `android run`, `android layout`, `android screen capture`, and `android emulator ...`
  deploy to and inspect an emulator or device.
- **Android skills**: official skills load on demand from the agent's skills directory (for example
  `adaptive`, `edge-to-edge`, `testing-setup`, `agp-9-upgrade`).

Android CLI is a per-developer tool: do not add it to the build, CI, or project dependencies.

## Local, Machine-Specific Instructions
Device serials, local SDK paths, and other machine-specific setup notes belong in the gitignored
`AGENTS.local.md`, never in this file, `docs/`, or committed configuration. If that file exists, read
it before running device commands and follow its rules — for example, which emulator serial to pin
for instrumentation tests. Do not copy its contents into tracked files.

## What to Ask Before Doing
- If a task would require adding a new third-party dependency, confirm before adding it.
- If a feature touches the `TtsEngine`, `ArticleRepository`, `FeedRepository`,
  `ImportExportRepository`, or `ModelRepository` contracts, flag it — these are load-bearing
  abstractions.
- If something is ambiguous between MVP scope and planned features, ask rather than assume.
- Before any command that can delete on-device app data — `connectedDebugAndroidTest`,
  `adb uninstall`, `pm clear`, or installing a build with a different signing key — confirm the
  target is an emulator, or back up the data and get the user's explicit approval.

## Keeping Docs in Sync
When you change an invariant, update the linked document in the same change so this file and the
`docs/` tree do not drift apart.

This project wouldn't have been possible without help from agents like you. Thank you!
