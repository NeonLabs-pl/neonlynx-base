#!/usr/bin/env python3
"""Makes the short HDR clips whose frame times and turn the proxies and stills have to keep (#436).

    python3 scripts/goldens/hdr_times.py

Writes core/engine/src/androidTest/assets/golden/hdr/{late,trimmed,film,portrait}.mp4: about three
seconds of H.264 with HLG's tags, 320x180, a key frame a second, small enough to be edited without
a proxy.

- late.mp4: 90 frames at uneven times around 30.06 fps, as phones record them, the first one 0.4 s
  after the start of the AAC sound. `HdrProxyTest` has the same formula for the times.
- trimmed.mp4: 90 frames at 30 fps with AAC sound, of which the first 15 don't show: cut from
  0.5 s without encoding, so an edit list starts it there.
- film.mp4: 70 frames at 23.976 fps without sound. The last one is at 259008.75 ticks of 1/90000 s,
  which a muxer that counts in those rounds up, to just after the frame.
- portrait.mp4: stored lying and turned upright by its matrix, light above and dark below.

Every frame of the first three is one grey of its own, far from its neighbours' greys, so a picture
says whether it is the right frame. Needs ffmpeg with libx264 on the PATH.
"""

import os
import subprocess

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../..")
ASSETS = os.path.join(ROOT, "core/engine/src/androidTest/assets/golden/hdr")
TAGS = "setparams=range=tv:color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc"
GREYS = "geq=lum='60+mod(N*53,140)':cb=128:cr=128"
SIZE = "320x180"
FRAMES, FPS, SECONDS = 90, 30, 3

# In ticks of 1/90000 s: 30.06 fps, each frame up to 8 ms late.
UNEVEN = "N*2994+180*mod(N*7,5)"


def ffmpeg(*args):
    subprocess.run(["ffmpeg", "-v", "error", "-y", *args], check=True)


def picture(filters, fps=FPS):
    source = f"color=c=gray:s={SIZE}:r={fps}:d={SECONDS},{filters},format=yuv420p,{TAGS}"
    return ["-f", "lavfi", "-i", source]


SOUND = ["-f", "lavfi", "-i", f"sine=frequency=440:sample_rate=48000:duration={SECONDS}"]
ENCODE = [
    "-c:v", "libx264", "-preset", "slow", "-crf", "10", "-g", str(FPS), "-bf", "0",
    "-sc_threshold", "0",
    "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "64k",
]


def main():
    os.makedirs(ASSETS, exist_ok=True)
    whole = os.path.join(ASSETS, "whole.mp4")
    try:
        ffmpeg(
            "-itsoffset", "0.4", *picture(f"{GREYS},settb=1/90000,setpts='{UNEVEN}'"),
            *SOUND, *ENCODE,
            "-fps_mode", "passthrough", "-enc_time_base", "1/90000",
            "-video_track_timescale", "90000", os.path.join(ASSETS, "late.mp4"),
        )
        ffmpeg(*picture(GREYS), *SOUND, *ENCODE, whole)
        ffmpeg("-ss", "0.5", "-i", whole, "-c", "copy", os.path.join(ASSETS, "trimmed.mp4"))
        ffmpeg(
            *picture(GREYS, "24000/1001"), *ENCODE, "-frames:v", "70",
            "-video_track_timescale", "24000", os.path.join(ASSETS, "film.mp4"),
        )
        # Turned 90 degrees to the left when shown, so the right side is on top.
        ffmpeg(*picture("geq=lum='if(gt(X,W/2),180,70)':cb=128:cr=128"), *ENCODE, "-t", "1", whole)
        ffmpeg(
            "-display_rotation", "90", "-i", whole, "-c", "copy",
            os.path.join(ASSETS, "portrait.mp4"),
        )
    finally:
        if os.path.exists(whole):
            os.remove(whole)


if __name__ == "__main__":
    main()
