# Architecture Overview

Narra follows a Clean Architecture approach with a clear separation of concerns: **UI → ViewModel → Repository → Data sources**.

## Layers

- **UI Layer**: Built with **Jetpack Compose**. ViewModels observe state from the domain layer and are kept free of Android framework dependencies to ensure testability. Includes home screen widgets built with **Jetpack Glance**. The palette, typography, component patterns, and preview/screenshot conventions are documented in [DESIGN.md](DESIGN.md).
- **Domain Layer**: The "brain" of the app. Contains domain models (`Article`, `ContentBlock`, `RichText`, `TtsModel`) and core interfaces (`TtsEngine`, `ContentRepository`).
- **Data Layer**: Implementation of repositories. Handles data orchestration between local storage and remote APIs. Contains the Room entities (`ArticleEntity`, `FeedEntity`, `TtsModelEntity`) and maps them to the domain models. Data is encrypted using **SQLCipher** (key held in the Android Keystore). If the database file exists but cannot be opened with the current passphrase, `DatabaseModule` backs it up and recreates it rather than crashing. This only affects development installs and users who lost their key; changes to the key handling must preserve this behavior or provide a migration path.

## Key Components

### `TtsEngine`
Abstracts the underlying speech synthesis. Implementations like `AndroidTtsEngine` (system TTS) and `SherpaTtsEngine` (on-device AI) are interchangeable.

### `ContentRepository`
The central hub for data, exposed as a composite interface over the specialized repositories
(`ArticleRepository`, `FeedRepository`, `ImportExportRepository`). It handles fetching from RSS
(via **RssParser**), parsing EPUBs (via **Epublib**), and extracting Web content (via
**Readability4J**), normalizing everything into the common `Article` model. It also manages
database operations, feed subscriptions, and backup/restore functionality.

Saved web articles are persisted like RSS articles; always persist the source URL so the content
can be refreshed if the page changes. The article's origin is inferred from its source flags and URL
scheme (for example, `epub://` for imported books), and is otherwise transparent to the rest of the
app. See [CONTENT_PARSING.md](CONTENT_PARSING.md) for details.

### `ImageDataSource`
Handles the downloading and local persistence of images for articles and feeds, ensuring they are available for offline listening. When a feed item carries no image of its own (for example, feeds whose `<description>` is empty), a bounded number of new inbox items per refresh are looked up in the article page's prefix and their OpenGraph/JSON-LD preview image is stored like a feed image; see [CONTENT_PARSING.md](CONTENT_PARSING.md#preview-thumbnails).

### `HtmlParser`
Located in `data/parsing` (`HtmlParser.kt`), it is responsible for converting raw HTML content from various sources into a list of `ContentBlock`s, which are then used for both UI rendering and TTS synthesis.

### `ModelRepository`
Manages the lifecycle of on-device AI models. It handles downloading from remote sources, local storage management, and versioning.

### `CustomPronunciationRepository`
Stores the user's word/phrase pronunciations in the settings DataStore with their canonical IPA and
original input notation (American English ARPAbet or English X-SAMPA). The lexicon patcher appends
them to the merged Sherpa-ONNX lexicon, and the pronunciation settings screen reads and edits them;
see [TTS_ENGINES.md#custom-pronunciations](TTS_ENGINES.md#custom-pronunciations).

### `ChimeRepository`
Owns the optional user-supplied chime that plays before a queued article's title. Imported audio is
validated (supported container, 5 MB and 10 s limits, decodable) and copied into
`filesDir/chimes/`; `PlaybackSettingsManager` only stores the display name. `ChimePlayer` plays the
stored file, falling back to the bundled `chime_default` resource when there is none or it fails to
load. The bundled chime is synthesized in-repo; see [ASSETS.md](ASSETS.md).

## Data Persistence

Narra uses **Room** for local persistence, ensuring that all articles and settings are available offline.

- **`ArticleEntity`**: Stores article content, metadata, and playback progress (percentage, paragraph index, word offset).
- **`ArticleSummary`**: The projection list screens read. It carries the same metadata but not the
  HTML `content`, plus a SQL-computed `hasContent` flag, so queue/inbox/history/feed queries never
  move article bodies through the cursor window. `getArticleById` is the full row.
- **`FeedEntity`**: Stores RSS feed subscriptions and sync settings.
- **`TtsModelEntity`**: Tracks downloaded TTS models and their local file paths.

### Database Migrations

Room schema JSON files are exported to `app/schemas/` and versioned. `AppDatabase.MIN_SUPPORTED_VERSION`
(see `AppDatabase.kt`) marks the oldest schema that was ever released.

- **Version >= `MIN_SUPPORTED_VERSION`**: a real `Migration` must be provided. Missing migrations
  are treated as programming errors and will crash on startup.
- **Version < `MIN_SUPPORTED_VERSION`**: these schemas were never exported, so no faithful
  migration path exists. `DatabaseModule` whitelists them via
  `fallbackToDestructiveMigrationFrom(...)`, which recreates the database instead of crashing.
  This only affects pre-release development installs.

When changing a Room `@Entity` (adding/removing fields, changing indices, and so on), you **must**:

1. Increment the `version` number in `AppDatabase.kt`.
2. Provide a `Migration` in `DatabaseModule.kt` for every version `>= MIN_SUPPORTED_VERSION`.
3. Update the relevant `@Index` annotations on the entity.
4. Preserve existing data, or migrate it correctly (for example, supplying defaults for new columns).
5. Add a `DatabaseMigrationTest` case.

Failure to do this will crash the app on startup for existing users. New contributors should also
read [CONTRIBUTING.md#database-changes](CONTRIBUTING.md#database-changes).

## Background Work

Narra utilizes **WorkManager** for reliable background operations:
- **`DownloadWorker`**: Manages the multi-part download of large TTS models.
- **`SyncManager`**: Schedules the periodic RSS refresh (`FeedRefreshWorker`) and the backup/restore workers.
- **`DatabaseExportWorker` / `DatabaseImportWorker`**: Handles the file-based backup and restore system.

## Project Structure

```
app/
  src/main/
    java/com/mienaiknife/narra/
      data/          # Room entities, workers, models
        local/       # Local database, DAOs, and data sources (Epub, Opml, Image)
        parsing/     # HTML parsing into ContentBlocks (HtmlParser)
        remote/      # Remote data sources (Web, Feed)
        repositories/# Repository implementations
        settings/    # Settings/DataStore managers (Sync, Download)
      domain/        # Models (Article), repository interfaces
      tts/           # TTS engine implementations
        android/     # Android built-in TTS
        ondevice/    # On-device AI TTS (Sherpa-ONNX)
        common/      # Delegating engine and shared logic
      ui/            # Composables, ViewModels, Theme, Models
        widget/      # Glance-based home screen widgets
      utils/         # Core utilities (Security, Notifications)
      service/       # PlaybackService (Media3), SyncManager
      playback/      # TtsPlayer and PlaybackManager
      di/            # Hilt dependency injection modules
```

## Technologies
- **Language**: Kotlin
- **UI**: Jetpack Compose & Jetpack Glance (Widgets)
- **Async**: Coroutines & Flow
- **Audio**: Media3 (session/notification) with system or on-device TTS producing the audio
- **Image Loading**: Coil
- **Dependency Injection**: Hilt
- **Persistence**: Room & SQLCipher (Encryption)
- **Background**: WorkManager
- **Parsing**: RssParser, Readability4J, Epublib
- **On-Device AI TTS**: Sherpa-ONNX
- **Build**: Gradle with Kotlin DSL
