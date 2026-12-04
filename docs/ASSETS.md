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

## Letter-to-sound rules

- **File:** `app/src/main/resources/com/mienaiknife/narra/tts/ondevice/lts-en-us.txt` (261,670 bytes)
- **Author:** Carnegie Mellon University and Sun Microsystems (FreeTTS / Flite)
- **License:** BSD-style, reproduced in `app/src/main/res/raw/license_freetts.txt`
- **Provenance:** copied unmodified from
  [FreeTTS](https://github.com/JVoiceXML/FreeTTS) `FreeTTS/src/main/resources/com/sun/speech/freetts/en/us/cmulex_lts.txt`.
  It is the CMU6 letter-to-sound decision tree (13,100 states), not a pronunciation lexicon and not
  derived from espeak-ng. `LtsRules` parses it at first use; `EnglishLtsGraphemeToPhoneme` maps its
  ARPAbet output to the shared lexicon's IPA inventory.
- **SHA-256:** `98d66f0e8392819917af9099583c9ef09c2635c98d378380c419e6daeee4918a`
