#!/usr/bin/env python3
"""Makes what the HDR tests check against (#429, ADR 0009), with clipra-desktop's own script.

    python3 scripts/goldens/hdr_cards.py PATH/TO/clipra-desktop/scripts/goldens/hdr_tone_map.py

The desktop's script defines two test cards, HLG and PQ, as 10-bit code values, and computes the
SDR picture of each in double precision. From it this one writes:

- core/model/src/test/resources/hdr-to-sdr.tsv: for the middle of each of the 40 patches and for
  each of the 160 steps of the ramp, the code values (Y, Cb, Cr) and the SDR colour in levels (0
  to 255): with BT.2020's primaries, then with BT.709's. The script knows only BT.2020, so for
  BT.709 its matrix between the two is left out.
- core/engine/src/androidTest/assets/golden/hdr/{hlg,pq}.mp4: the cards as an emulator can decode
  them, 8-bit H.264 with the HDR tags, four times as large (640x384, small enough to be edited
  without a proxy), a second at 30 fps.
- {hlg,pq}.png beside them: the SDR picture of each, from the 8-bit code values.

Needs ffmpeg with libx264 on the PATH and nothing outside Python's standard library. The script
used was clipra-desktop's at 9a778ec.
"""

import importlib.util
import os
import subprocess
import sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../..")
TABLE = os.path.join(ROOT, "core/model/src/test/resources/hdr-to-sdr.tsv")
ASSETS = os.path.join(ROOT, "core/engine/src/androidTest/assets/golden/hdr")
SCALE, FRAMES, FPS = 4, 30, 30
TAGS = {"hlg": "arib-std-b67", "pq": "smpte2084"}


def load(path):
    spec = importlib.util.spec_from_file_location("hdr_tone_map", path)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


def signal(desktop, code):
    """10-bit limited range Y'CbCr (BT.2020) to R'G'B', as the desktop's script reads a pixel."""
    kr, kb = desktop.K2020[0], desktop.K2020[2]
    kg = 1 - kr - kb
    y, u, v = (code[0] - 64) / 876, (code[1] - 512) / 896, (code[2] - 512) / 896
    rgb = (
        y + 2 * (1 - kr) * v,
        y - 2 * kb * (1 - kb) / kg * u - 2 * kr * (1 - kr) / kg * v,
        y + 2 * (1 - kb) * u,
    )
    return [min(max(c, 0.0), 1.0) for c in rgb]


def table(desktop):
    lines = ["transfer\tpart\ty\tcb\tcr\tr\tg\tb\tr709\tg709\tb709"]
    to_709 = desktop.TO_709
    for transfer in ("hlg", "pq"):
        luma, cb, cr = desktop.card(transfer)
        spots = [("patch", c * 16 + 8, r * 16 + 8) for r in (0, 1, 4, 5) for c in range(10)]
        spots += [("ramp", x, 48) for x in range(desktop.WIDTH)]
        for part, x, y in spots:
            code = (luma[y][x], cb[y // 2][x // 2], cr[y // 2][x // 2])
            colours = []
            for matrix in (to_709, [[1, 0, 0], [0, 1, 0], [0, 0, 1]]):
                desktop.TO_709 = matrix
                colours += desktop.to_sdr(signal(desktop, code), transfer)
            desktop.TO_709 = to_709
            cells = [transfer, part, *code, *(f"{255 * c:.3f}" for c in colours)]
            lines.append("\t".join(map(str, cells)))
    os.makedirs(os.path.dirname(TABLE), exist_ok=True)
    with open(TABLE, "w", newline="\n") as f:
        f.write("\n".join(lines) + "\n")


def clip(desktop, transfer):
    planes = [[[(v + 2) // 4 for v in row] for row in plane] for plane in desktop.card(transfer)]
    frame = b"".join(
        bytes(v for v in row for _ in range(SCALE)) * SCALE for plane in planes for row in plane
    )
    tags = TAGS[transfer]
    subprocess.run(
        [
            "ffmpeg", "-v", "error", "-y",
            "-f", "rawvideo", "-pix_fmt", "yuv420p", "-r", str(FPS),
            "-s", f"{desktop.WIDTH * SCALE}x{desktop.HEIGHT * SCALE}", "-i", "-",
            "-vf", f"setparams=range=tv:color_primaries=bt2020:color_trc={tags}:colorspace=bt2020nc",
            "-c:v", "libx264", "-preset", "slow", "-crf", "4", "-g", str(FPS), "-bf", "0",
            "-profile:v", "high", "-pix_fmt", "yuv420p", "-color_range", "tv",
            "-color_primaries", "bt2020", "-color_trc", tags, "-colorspace", "bt2020nc",
            "-movflags", "+faststart", "-an", os.path.join(ASSETS, f"{transfer}.mp4"),
        ],
        input=frame * FRAMES,
        check=True,
    )
    # Eight bits hold the code values' first eight: y / 219 is (4 * (y + 16) - 64) / 876.
    exact = [[[4 * v for v in row] for row in plane] for plane in planes]
    picture = desktop.expected(*exact, transfer)
    desktop.write_png(os.path.join(ASSETS, f"{transfer}.png"), picture)


def main():
    if len(sys.argv) != 2:
        sys.exit(__doc__)
    desktop = load(sys.argv[1])
    desktop.check_reference()
    table(desktop)
    os.makedirs(ASSETS, exist_ok=True)
    for transfer in TAGS:
        clip(desktop, transfer)


if __name__ == "__main__":
    main()
