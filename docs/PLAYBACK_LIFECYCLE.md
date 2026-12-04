# Playback Service & Lifecycle

Audio playback in Narra is handled by a specialized implementation of the Media3 API, allowing for a consistent experience across system controls while utilizing on-device or cloud TTS.

## Architecture

Narra bridges the gap between traditional media players and Text-to-Speech engines by implementing a custom `TtsPlayer`.

### Components

- **`TtsPlayer`**: A custom implementation of Media3's `BasePlayer`. It wraps a `TtsEngine` and translates standard Media3 commands (play, pause, seek) into TTS actions. It also manages audio focus, noisy intents (headphone unplugging), and wake locks.
- **`PlaybackService`**: A `MediaLibraryService` (a `MediaSessionService`) that hosts the `TtsPlayer`. It provides the `MediaSession` that enables system-wide media controls, lock screen integration, and foreground service persistence.
- **`PlaybackManager`**: A singleton coordinator that manages the high-level playback state. It handles the transition between articles and manages the sleep timer.
- **`PlaybackSettingsManager`**: Manages user preferences for playback, such as skip times, auto-play settings, and the selected TTS engine/model.
- **`TtsEngine`**: The underlying interface for actual speech synthesis (e.g., `AndroidTtsEngine`, `SherpaTtsEngine`).

## State Contract

`TtsPlayer` (built on Media3's `SimpleBasePlayer`) has a strict state contract: **if a
`PlaybackException` is reported in `getState()`, the playback state MUST be `STATE_IDLE`.**
Violating this causes internal Media3 crashes.

## Samsung-Specific Optimizations

Narra includes critical workarounds for Samsung (One UI) devices to ensure control responsiveness and hardware button priority:
- **Reflection-based MBR**: Manually setting the `MediaButtonReceiver` on the underlying `MediaSessionCompat`.
- **Session Extras**: Using `android.media.IS_EXPLICIT` and `EXTRA_SLOT_RESERVATION` to claim system priority.
- **Widget Intents**: Using direct `Intent` signals to `PlaybackService` instead of `MediaController` for zero-latency widget actions.

Samsung devices require a valid `MediaButtonReceiver` `PendingIntent` on the underlying
`MediaSessionCompat` and an active session to prioritize hardware controls. Call
`MediaSessionUtils.forceActivationAndMbr()` whenever starting playback or reinforcing session
activation. See [samsung-media-session-fixes.md](samsung-media-session-fixes.md) for full technical
details.

**Playback must never run without `PlaybackService`.** The service owns the `MediaSession`, and
`TtsPlayer` is a process-wide singleton, so any code path that resumes audio must also start the
service. `PlaybackManager` enforces this by starting the service whenever `playWhenReady` becomes
true, including resumes that do not go through the play button (tapping a word in the reader calls
`seekToWord()` and speaks directly). Without a session the system logs
`updateMediaButtonSessionIfNeeded, skipping uid=…` and sends Bluetooth keys to the manifest
`MediaButtonReceiver`, which drops everything except PLAY on API 26+. See
[samsung-media-session-fixes.md#2b-every-resume-must-start-playbackservice](samsung-media-session-fixes.md#2b-every-resume-must-start-playbackservice).

## The Playback Flow

1. **Initialization**: When the app starts, `PlaybackManager` restores the last played article from `PlaybackSettingsManager`. A widget or media-button action can cold-start the process and request play before that asynchronous restore finishes; `PlaybackManager` keeps the request pending and starts the restored article once it is prepared.
2. **Loading Content**: When an article is selected, `PlaybackManager` parses the HTML content into `ContentBlock`s and hands the speakable text to `TtsPlayer`.
3. **Synthesis & Playback**:
    - `TtsPlayer` requests audio focus.
    - It instructs the `TtsEngine` to synthesize paragraph by paragraph, keeping a bounded
      look-ahead window of paragraphs queued (see [Bounded Synthesis Look-Ahead](#bounded-synthesis-look-ahead)).
    - It reports `STATE_BUFFERING` from the moment it hands a paragraph to the engine until the
      first `TtsState.Speaking` event (or an error/end). Sherpa-ONNX can spend several seconds
      synthesizing that first sentence; reporting `STATE_READY` early made `isPlaying` true and
      showed the pause icon while the user still heard silence. `PlaybackManager.isBuffering`
      mirrors it, so the reader controls, mini player, queue rows, and home-screen widget swap
      their play/pause icon for a spinner.
    - Once the engine is producing audio, `TtsPlayer` updates its playback state to `STATE_READY`,
      allowing `PlaybackService` to enter the foreground.
4. **Synchronization**: As the `TtsEngine` speaks, it reports word-level progress. `TtsPlayer` translates these into `PositionInfo` updates, which the UI uses to highlight the current word/paragraph. Character offsets are mapped back through `SpeakableText.mapTtsRangeToOriginal`, not by mapping the two endpoints independently: a spoken range that overlaps a shortened-link replacement (for example any word of "link to example.com") highlights the whole original URL instead of a slice of it. While a paragraph is current but the engine has not reported a word yet (buffering, the first word after a paragraph change, or the gap after `Finished`), `TtsPlayer` reports the word at the resume offset so on-screen text always has a word highlight. Image alt text is the exception: it has no on-screen word, so the reader tints the block instead.
5. **Article Transition**: When an article ends, `PlaybackManager` automatically fetches the next item from the `ContentRepository` queue, potentially playing a chime and announcing the new title. Marking the finished article as finished removes it from the queue, so `PlaybackManager` holds it as the current article until the next one is swapped in; otherwise the queue observer would clear it and an open reader (which closes when the current article becomes null) would leave the screen mid-transition. `ChimePlayer` plays the user's custom chime when one is stored and falls back to the bundled `chime_default` resource otherwise, so a missing or broken custom file never silences the transition. Notification artwork prefers the on-disk copy (`Article.localImageUrl`), because feed thumbnails and imported EPUB covers are already cached by `ImageDataSource`; only remote images are handed to Coil.

## Audio Focus & Interruptions

`TtsPlayer` manages `AudioManager.OnAudioFocusChangeListener`. 
- **Focus Loss**: The player pauses and abandons locks.
- **Transient Loss**: For notifications or navigation prompts, the player pauses synthesis and resumes once focus is regained.
- **Becoming Noisy**: If headphones are unplugged, `TtsPlayer` receives a broadcast and pauses playback immediately.

## Position Mapping

Because TTS doesn't have a fixed "duration" in the traditional sense, Narra estimates one from the
text and reports it in **real milliseconds**, the same unit Media3 uses:

- **Pace**: ~150 words per minute (400 ms per word, `ESTIMATED_MS_PER_WORD` in `TtsPlayer.kt`). Every
  paragraph is worth at least one word, so an empty paragraph still owns a seekable slice.
- **Duration**: the sum of the per-paragraph estimates.
- **Position**: the start of the current paragraph plus the estimate for the current word offset.

The unit matters beyond the progress bar. Media3 resolves `seekForward()`/`seekBack()` by adding the
configured increment to the position the player reports, and the `MediaSession` extrapolates that
position at the playback speed. A unit that runs faster than the audio makes "forward 30 s" jump
dozens of paragraphs, and the reported position then snaps backwards when the next paragraph starts.

### Seek semantics

- Relative seeks (`COMMAND_SEEK_FORWARD` / `COMMAND_SEEK_BACK`) are recomputed from the paragraph
  and word that are actually playing instead of trusting the absolute target Media3 derived.
- The target is converted to a paragraph plus a character offset, and that offset is snapped back to
  the start of a word (`snapToWordStart`, using the same `isHighlightWordSeparator` notion as the
  highlighter), so the engine is never handed the tail of a word ("eading" for "reading").
- `COMMAND_SEEK_TO_NEXT` / `COMMAND_SEEK_TO_PREVIOUS` for a different media item still route to
  `onSkipNext` / `onSkipPrevious`; an ignored seek (`INDEX_UNSET` + `TIME_UNSET`) is a no-op instead
  of a skip.
- Positions before the first paragraph and past the last one clamp into the first/last paragraph.

## Bounded Synthesis Look-Ahead

`TtsPlayer` does **not** enqueue the whole article. It keeps the paragraph being played plus a
window of estimated audio ahead of it queued, and extends the window every time playback advances.
The window is measured in spoken time (`PARAGRAPH_LOOK_AHEAD_MS`, currently 30 s), capped by
`MAX_QUEUED_PARAGRAPHS` (16), rather than in paragraphs: a heading, a two-word label and a blank
list marker can add up to less than two seconds of audio. With a fixed two-paragraph window those
drained before the engine had started the long paragraph after them, and the shortfall played as a
multi-second silence at the start of that paragraph — most visible before quoted social-media posts,
which often follow a run of such short blocks. Sizing by audio time keeps the engine fed while still
queueing only one paragraph when that paragraph alone is long. Each queued paragraph becomes seconds
of buffered PCM inside the engine, so enqueueing a 263-paragraph EPUB book used to synthesize
minutes ahead of the speaker: CPU held at 250–390 %, `dumpsys meminfo` above 1 GB TOTAL PSS (≈750 MB
native heap), and the memory did not come back after pausing.

Consequences to keep in mind:

- End of article is "the last paragraph finished", not "the last enqueued request finished".
- Pause, resume, seek and article changes restart the window at the paragraph being played.
- The engine bounds its own queues as well: `utteranceQueue`, `synthesizedQueue` and each
  per-stream event channel have small capacities, every producer uses a suspending `send`, and one
  serialized forwarder coroutine preserves `enqueue()` order for the non-suspending caller. A single
  very long paragraph therefore cannot balloon memory either, and the queued text beyond those
  buffers is small.
- Cancelling playback does not just drain those queues: `SherpaTtsEngine.stop()` bumps the session
  and restarts the synthesis and playback workers. A bounded `send()` suspends, so draining the
  queues cannot wake a producer already blocked on a per-stream event channel whose consumer has
  gone away; without the restart every later `speak()`/`enqueue()` waited behind that stuck
  coroutine and playback stayed in `STATE_BUFFERING` (the UI showed "Preparing audio" forever).

## Audio Prebuffering

`SherpaTtsEngine` creates its `AudioTrack` lazily on the first synthesized chunk (AudioFlinger
reclaims a silent track after ~0.5 s) and starts playback only once `PREBUFFER_SECONDS` (1 s) of the
stream is queued, or when the stream's `Finished` event arrives for an utterance shorter than that.
The start threshold stays at ~50 ms so a short clip is heard as soon as it is buffered instead of
draining into an underrun while the next sentence is still being synthesized.

