#!/usr/bin/env python3
"""Makes the short clips whose frame times, turn and edit lists Clipra has to keep (#436, #437).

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
says whether it is the right frame.

And golden/edits/{untouched,cut,cut-behind-key,late-sound,cut-both-ends,late-cut-sound,
late-cut-picture,late-picture,late-picture-silent,late-both,late-cut-both,leading-cut,leading}.mp4:
the same greys in SDR, with B-frames. The last two are HEVC, the others H.264. But for the silent
ones, a beep starts with frame 45 and lasts half a second. The sound is AAC.

- untouched.mp4: 90 frames at 30 fps, never cut. Its edit lists only take off the delay of the
  B-frames and of the AAC encoder.
- cut.mp4: that one cut from 0.5 s without encoding, half-way between two key frames.
- cut-behind-key.mp4: all of its frames, with edit lists that start at 1.2 s, behind the second key
  frame, as an editor writes them that copies the file whole.
- late-sound.mp4: the sound starts 0.38 s after the picture, the beep still with frame 45.
- cut-both-ends.mp4: untouched's samples, with edit lists from 0.5 to 2.1 s (#441).
- late-cut-sound.mp4: untouched's samples, its sound starting 0.4 s after the picture and from its
  0.5 s on, so the beep comes at 1.4 s (#441).
- late-cut-picture.mp4: untouched's samples, its picture starting 0.7 s after the sound and from
  its 0.5 s on, so frame 15 is the first that shows, at 0.7 s (#450).
- late-picture.mp4: untouched's samples, its picture starting 0.4 s after the sound, nothing cut
  off (#450).
- late-picture-silent.mp4: late-picture's picture without its sound (#452).
- late-both.mp4: late-picture, its sound starting 0.3 s late too, so nothing starts at 0 and the
  beep comes at 1.8 s (#452).
- late-cut-both.mp4: late-cut-picture, its sound starting 0.3 s late too (#452).
- leading-cut.mp4: cut without encoding at the key frame at 1 s, which comes ahead of frames 28 and
  29 in the file and shows after them. Its edit lists cut those two off, so frame 30 is the first
  that shows, at 0.1 s. Without sound (#452).
- leading.mp4: the same cut without edit lists, so frame 28 shows first, at 0.033 s (#452).

Needs ffmpeg with libx264 and libx265 on the PATH.
"""

import os
import struct
import subprocess

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../..")
ASSETS = os.path.join(ROOT, "core/engine/src/androidTest/assets/golden/hdr")
EDITS = os.path.join(ROOT, "core/engine/src/androidTest/assets/golden/edits")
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


def beep(start, seconds):
    on = f"between(t,{start},{start + 0.5})"
    source = f"sine=frequency=440:sample_rate=48000:duration={seconds}"
    return ["-f", "lavfi", "-i", f"{source},volume=8:enable='{on}',volume=0:enable='not({on})'"]


def start_later(source, target, seconds, end=None):
    """Copies a file whose tracks have one edit each, starting them [seconds] later and, with [end],
    ending them that many seconds after the old start."""
    data = bytearray(open(source, "rb").read())

    def box(name, start=0):
        return data.index(name, start) + 4

    movie_scale = struct.unpack_from(">I", data, box(b"mvhd") + 12)[0]
    track = 0
    for _ in range(data.count(b"trak")):
        track = box(b"trak", track)
        scale = struct.unpack_from(">I", data, box(b"mdhd", track) + 12)[0]
        edit = box(b"elst", track) + 8
        length, start = struct.unpack_from(">Ii", data, edit)
        if end is None:
            length -= round(seconds * movie_scale)
        else:
            length = round((end - seconds) * movie_scale)
        struct.pack_into(">Ii", data, edit, length, start + round(seconds * scale))
        struct.pack_into(">I", data, box(b"tkhd", track) + 20, length)
        struct.pack_into(">I", data, box(b"mvhd") + 16, length)
    with open(target, "wb") as out:
        out.write(data)


def delay_track(source, target, seconds, tick, picture=False):
    """Copies a file whose first track is the picture and second and last the sound, each with one
    edit, playing the sound, or the [picture], from [tick] of its track on, [seconds] after the
    file's start. The edit list grows by an entry, and the file gets longer when that track then
    ends last; ffmpeg writes `moov` last, so no sample moves."""
    data = bytearray(open(source, "rb").read())
    moov = data.index(b"moov")
    mvhd = data.index(b"mvhd", moov)
    movie_scale, movie_length = struct.unpack_from(">II", data, mvhd + 16)
    track = data.index(b"trak", moov) if picture else data.rindex(b"trak")
    tkhd, edts, elst, mdhd = (data.index(n, track) for n in (b"tkhd", b"edts", b"elst", b"mdhd"))
    scale = struct.unpack_from(">I", data, mdhd + 16)[0]
    length, start = struct.unpack_from(">Ii", data, elst + 12)
    empty = round(seconds * movie_scale)
    length -= round((tick - start) * movie_scale / scale)
    struct.pack_into(">I", data, mvhd + 20, max(movie_length, empty + length))
    struct.pack_into(">I", data, tkhd + 24, empty + length)
    struct.pack_into(">Ii", data, elst + 12, length, tick)
    struct.pack_into(">I", data, elst + 8, 2)
    # A box's size is in the four bytes before its name.
    for name in (moov, track, edts, elst):
        struct.pack_into(">I", data, name - 4, struct.unpack_from(">I", data, name - 4)[0] + 12)
    # The empty edit: its length, no media time, normal speed.
    data[elst + 12:elst + 12] = struct.pack(">IiI", empty, -1, 1 << 16)
    with open(target, "wb") as out:
        out.write(data)


SOUND = ["-f", "lavfi", "-i", f"sine=frequency=440:sample_rate=48000:duration={SECONDS}"]
ENCODE = [
    "-c:v", "libx264", "-preset", "slow", "-crf", "10", "-g", str(FPS), "-bf", "0",
    "-sc_threshold", "0",
    "-pix_fmt", "yuv420p", "-c:a", "aac", "-b:a", "64k",
]


def edits():
    os.makedirs(EDITS, exist_ok=True)

    def path(name):
        return os.path.join(EDITS, name)

    tags = "setparams=range=tv:color_primaries=bt709:color_trc=bt709:colorspace=bt709"
    source = f"color=c=gray:s={SIZE}:r={FPS}:d={SECONDS},{GREYS},format=yuv420p,{tags}"
    whole, sound = path("untouched.mp4"), path("sound.m4a")
    leading = path("whole-hevc.mp4")
    b_frames = [*ENCODE]
    b_frames[b_frames.index("-bf") + 1] = "2"
    try:
        ffmpeg("-f", "lavfi", "-i", source, *beep(1.5, SECONDS), *b_frames, whole)
        ffmpeg("-ss", "0.5", "-i", whole, "-c", "copy", path("cut.mp4"))
        start_later(whole, path("cut-behind-key.mp4"), 1.2)
        start_later(whole, path("cut-both-ends.mp4"), 0.5, end=2.1)
        delay_track(whole, path("late-cut-sound.mp4"), 0.4, 25_024)
        delay_track(whole, path("late-cut-picture.mp4"), 0.7, 8_704, picture=True)
        delay_track(whole, path("late-picture.mp4"), 0.4, 1_024, picture=True)
        ffmpeg("-i", path("late-picture.mp4"), "-an", "-c", "copy", path("late-picture-silent.mp4"))
        delay_track(path("late-picture.mp4"), path("late-both.mp4"), 0.3, 1_024)
        delay_track(path("late-cut-picture.mp4"), path("late-cut-both.mp4"), 0.3, 1_024)
        ffmpeg(*beep(1.1, 2.6), "-c:a", "aac", "-b:a", "64k", sound)
        ffmpeg(
            "-itsoffset", "0.4", "-i", sound, "-i", whole, "-map", "1:v", "-map", "0:a",
            "-c", "copy", path("late-sound.mp4"),
        )
        # Two frames may lead a key frame. info=0 keeps the machine's data out of the file.
        ffmpeg(
            "-f", "lavfi", "-i", source, "-c:v", "libx265", "-preset", "slow", "-crf", "10",
            "-x265-params", "open-gop=0:radl=2:keyint=30:min-keyint=30:scenecut=0:bframes=2:"
            "b-adapt=0:b-pyramid=0:info=0:log-level=error",
            "-tag:v", "hvc1", "-pix_fmt", "yuv420p", leading,
        )
        cut = ["-ss", "1.05", "-i", leading, "-c", "copy", "-avoid_negative_ts", "make_zero"]
        ffmpeg(*cut, path("leading-cut.mp4"))
        ffmpeg(*cut, "-use_editlist", "0", path("leading.mp4"))
    finally:
        for temporary in (sound, leading):
            if os.path.exists(temporary):
                os.remove(temporary)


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
    edits()


if __name__ == "__main__":
    main()
