# Testing Guide

This guide explains the testing strategy for Narra and how to run and write tests.

## Test Levels

### Unit Tests
- **Location**: `app/src/test/java/`
- **Focus**: Business logic in ViewModels, Use Cases, and Repository logic that doesn't depend on the Android framework.
- **Run command**: `./gradlew test`

### Instrumented Tests
- **Location**: `app/src/androidTest/java/`
- **Focus**: UI components (Compose), Room database migrations, and logic that requires an Android environment.
- **Run command**:
  ```bash
  adb devices -l
  ANDROID_SERIAL=emulator-5554 ./gradlew connectedDebugAndroidTest
  ```

> **These tests delete app data.** Gradle installs both APKs and uninstalls them when the run
> finishes. That removes the app's databases, settings, and downloaded files even when every test
> passes — including subscriptions, queue items, and playback progress.

- **Always target an emulator.** Pin `ANDROID_SERIAL` to the emulator's serial. With more than one
  device attached, Gradle runs on every one, including a connected phone. Start an emulator with
  `android emulator ...` or `emulator -avd <name>` if none is running.
- **Never point the run at a phone with real data.** If a physical device is unavoidable, export a
  backup first (Settings → Downloads & Data → Export database, or enable auto-export), get the
  user's approval, and treat the device data as disposable. Android Auto Backup is not a reliable
  fallback for debug builds.
- **Scope the run while iterating** with
  `-Pandroid.testInstrumentationRunnerArguments.class=com.mienaiknife.narra.data.local.DatabaseMigrationTest`,
  but remember the data wipe still happens after a scoped run.

## Testing Specialized Components

### TTS Engines
Testing TTS engines can be tricky as they often depend on system services or large model files.
- **Mocking**: Use mocks or fakes for the `TtsEngine` interface when testing ViewModels or the `PlaybackService`.
- **Manual Verification**: Since audio quality is subjective, manual verification on a physical device is often required for new TTS providers.

### Content Parsing
- **Sample Data**: Use the assets folder to store sample EPUBs or HTML files to test parsing logic against known outputs.
- **Edge Cases**: Always test with malformed HTML or empty RSS feeds.

## Best Practices
- **Test-Driven Development**: We encourage writing tests before implementation for bug fixes and new features.
- **Avoid Flakiness**: Ensure tests are deterministic. Use `runTest` with a `StandardTestDispatcher` (or `UnconfinedTestDispatcher`) for coroutines, as `TestCoroutineDispatcher` is deprecated.
- **Coverage**: Aim for high coverage in the `domain` and `data` layers.

## Compose Preview Troubleshooting

Compose previews are rendered by Android Studio from the app's compiled output in `app/build`, using
the dependency classpath the IDE cached during its last sync/build. When that cache is older than
the project's Compose toolchain, a preview can fail in a way that looks like a code defect.

**Symptoms.** The preview pane shows "Preview has Render Errors" with one of:

- `NoSuchMethodError` naming a Material3 function or constructor, for example
  `PullToRefreshKt.PullToRefreshBox-gMrHQkA(...)` or
  `SliderState.<init>(float, int, ClosedFloatingPointRange)`;
- an `UNRESOLVED_IMPORT` for a Compose/Material3 symbol while `./gradlew compileDebugKotlin`
  succeeds (for example `Unresolved reference 'ExposedDropdownMenu'`);
- only some previews failing — the ones that never call the changed APIs still render.

**Cause.** `app/build` was missing or stale (most often after *Build > Clean Project* without a
following build), so Studio reused a cached classpath that predates the current Compose BOM. The
compiled classes then call a Material3 1.5 API (what the project compiles against) while the preview
runtime links against Material3 1.4, which does not have it. A clean/broken preview is therefore a
tooling state problem, not evidence that the layout is wrong.

**Fix, in order:**

```bash
# 1. Rebuild so app/build exists and matches the current dependency graph
./gradlew :app:assembleDebug          # or Android Studio: Build > Rebuild Project
```

2. Refresh the preview (`Build & Refresh` in the preview pane).
3. If it still fails, *File > Invalidate Caches / Restart*, then rebuild again.
4. Confirm the code is fine with the authoritative check: `./gradlew verifyPaparazziDebug` renders
   the same composables on the JVM and fails the build on real visual changes.

Do not "fix" the code or downgrade Compose to satisfy the preview renderer. The project's
compatibility-coupled toolchain is defined in `gradle/libs.versions.toml` (see
[CONTRIBUTING.md](CONTRIBUTING.md#dependency-updates)); Paparazzi and CI, not the preview pane,
decide whether a UI change is correct.

### Rendering a preview from the command line

With Android Studio open on this project, the Android CLI can render a preview and optionally dump
its semantics tree, which is useful for checking a layout without leaving the terminal:

```bash
android studio render-compose-preview \
  app/src/main/java/com/mienaiknife/narra/ui/screens/VoicesSettingsScreen.kt \
  VoicesSettingsScreenPreview \
  --output-image-file=/tmp/narra-voices.png
```

A "Render Errors" result from this command has the same cause and fix as above.

## CI/CD
Every pull request runs the following checks via GitHub Actions (`.github/workflows/ci.yml`):
- `spotlessCheck` and `lintDebug` — code style and Android Lint
- `testDebugUnitTest` and `testReleaseUnitTest` — JVM unit tests
- `verifyPaparazziDebug` — screenshot verification
- `jacocoTestReport` — code coverage report (HTML/XML; uploaded as a CI artifact)
- `connectedDebugAndroidTest` on an Android emulator — instrumentation tests
- `assembleDebug`, `assembleDebugAndroidTest`, and `assembleRelease` — R8-minified release build

Ensure these pass locally before submitting.

### Low Memory Environments
If running the full suite causes memory issues on your machine, use the provided helper script:
```bash
./scripts/local-ci.sh --low-mem
```
Other useful flags:
- `--fast`: Skips Lint and screenshot tests.
- `--no-paparazzi`: Skips screenshot tests (which are memory intensive).
- `--low-mem`: Disables parallel execution and reduces Gradle heap size.
