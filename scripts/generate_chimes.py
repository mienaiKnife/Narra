#!/usr/bin/env python3
"""Generate Narra's bundled chime from scratch.

The output is synthesized here, so it ships under the project's Apache 2.0
license with no third-party samples and no attribution obligation. Provenance
is recorded in docs/ASSETS.md; re-running this script must reproduce the
committed file byte for byte (the synthesis is fully deterministic).

Usage:
    python3 scripts/generate_chimes.py [--out app/src/main/res/raw]

The script uses only the Python standard library so it runs anywhere the
project builds, with no extra dependencies.
"""

import argparse
import array
import hashlib
import math
import os
import struct
import sys

SAMPLE_RATE = 22050
DURATION_SECONDS = 1.2
CHANNELS = 1
SAMPLE_WIDTH_BYTES = 2
OUTPUT_NAME = "chime_default.wav"

# The chime is a two-note bell: a soft strike on C5 answered a beat later by
# G5, a perfect fifth above. The partials stay quiet in the upper harmonics so
# the result reads as a neutral notification rather than a bright music box.
NOTES = (
    # (start seconds, frequency Hz, gain)
    (0.00, 523.25, 1.00),  # C5
    (0.16, 783.99, 0.85),  # G5
)

# (frequency ratio to the note, amplitude, decay time constant in seconds)
PARTIALS = (
    (1.00, 0.60, 0.30),
    (2.00, 0.22, 0.22),
    (2.76, 0.10, 0.16),
    (4.07, 0.05, 0.10),
    (5.43, 0.02, 0.07),
)

ATTACK_SECONDS = 0.008
RELEASE_SECONDS = 0.05
PEAK = 0.72


def render_sample(time_seconds: float) -> float:
    """Return the mono sample value at a point in time."""
    value = 0.0
    for start, frequency, gain in NOTES:
        note_time = time_seconds - start
        if note_time < 0.0:
            continue
        for ratio, amplitude, tau in PARTIALS:
            envelope = math.exp(-note_time / tau)
            value += gain * amplitude * envelope * math.sin(
                2.0 * math.pi * frequency * ratio * note_time
            )
    return value


def render_frames() -> list[float]:
    total_frames = int(SAMPLE_RATE * DURATION_SECONDS)
    attack_frames = max(1, int(SAMPLE_RATE * ATTACK_SECONDS))
    release_frames = max(1, int(SAMPLE_RATE * RELEASE_SECONDS))
    frames = []
    for index in range(total_frames):
        value = render_sample(index / SAMPLE_RATE)
        if index < attack_frames:
            value *= 0.5 - 0.5 * math.cos(math.pi * index / attack_frames)
        remaining = total_frames - 1 - index
        if remaining < release_frames:
            value *= 0.5 - 0.5 * math.cos(math.pi * remaining / release_frames)
        frames.append(value)

    peak = max(abs(value) for value in frames)
    if peak <= 0.0:
        raise RuntimeError("synthesis produced silence")
    return [value * PEAK / peak for value in frames]


def write_wave(path: str, frames: list[float]) -> None:
    samples = array.array("h")
    for value in frames:
        clamped = max(-1.0, min(1.0, value))
        samples.append(int(round(clamped * 32767)))
    data = samples.tobytes()
    byte_rate = SAMPLE_RATE * CHANNELS * SAMPLE_WIDTH_BYTES
    block_align = CHANNELS * SAMPLE_WIDTH_BYTES
    header = b"RIFF" + struct.pack("<I", 36 + len(data)) + b"WAVE"
    header += b"fmt " + struct.pack(
        "<IHHIIHH",
        16,
        1,  # PCM
        CHANNELS,
        SAMPLE_RATE,
        byte_rate,
        block_align,
        SAMPLE_WIDTH_BYTES * 8,
    )
    header += b"data" + struct.pack("<I", len(data))

    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    with open(path, "wb") as output:
        output.write(header)
        output.write(data)


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--out",
        default="app/src/main/res/raw",
        help="directory for the generated WAV (default: app/src/main/res/raw)",
    )
    args = parser.parse_args()

    path = os.path.join(args.out, OUTPUT_NAME)
    write_wave(path, render_frames())

    with open(path, "rb") as generated:
        digest = hashlib.sha256(generated.read()).hexdigest()
    size = os.path.getsize(path)
    print(f"wrote {path} ({size} bytes)")
    print(f"sha256 {digest}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
