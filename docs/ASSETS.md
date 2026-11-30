# Bundled Assets

Assets that ship inside the APK and the provenance needed to justify redistributing them. F-Droid
applies the `NonFreeAssets` anti-feature to any media whose license forbids redistribution or
commercial use, so every entry here must name a license that permits both.

## Chime

- **File:** `app/src/main/res/raw/chime_default.wav` (22.05 kHz mono PCM, 1.2 s)
- **Author:** Narra contributors
- **License:** Apache License 2.0, the project license
- **Provenance:** generated in-repo, no third-party samples. Regenerate with
  `python3 scripts/generate_chimes.py`; the synthesis is deterministic, so the committed file must
  match the script's output byte for byte.
- **SHA-256:** `fb6ac511f81b7007b64b611046926762fb2331e88b6f088301f8dc6d1b10c792`

The previous `music_box_chime_positive.wav` and `vibraphone_chime_positive.wav` came from the
Chequered Ink "400 Sounds Pack", whose "free for commercial use" terms do not clearly permit
shipping the audio files inside a redistributed app. They were replaced for that reason.

Users can also pick their own chime in `Settings > Playback`. That file is copied into app-private
storage and never leaves the device, so it is user data, not a bundled asset.
