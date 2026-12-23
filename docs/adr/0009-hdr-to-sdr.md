# 0009. HDR videos: tone-mapped to SDR in Clipra's shader

- Status: Accepted
- Date: 2026-12-23
- Issues: #341
- Builds on: [0001](0001-media-engine.md). Clipra Desktop's ADR 0004 (point 7) decides the same for the desktop.

## Context
Clipra edits and exports SDR (BT.709). Many phones record HDR video: HLG or PQ (HDR10) in BT.2020, as 10-bit HEVC. Nothing in Clipra reads that, and the engine spike left open what to do about it.

The desktop's two HDR test cards on a Galaxy S9 (Android 10, a build of 1 December), against the SDR picture the desktop makes of them (#341). The numbers are the difference in levels (0 to 255), the worst channel of each of 40 patches, averaged:

| | HLG | PQ | SDR control |
|---|---|---|---|
| preview of a 1080p clip (plays the proxy) | 62 | 68 | 1 |
| the proxy file | 62 | 69 | 2 |
| export | 39 | 66 | 2 |
| the HDR signal shown as it is, for comparison | 39 | 66 | |

- **The export converts nothing.** It draws the HDR signal as if it were SDR, so the picture is flat: PQ white is grey 191.
- **The proxy is converted by Media3**, for a 500 cd/m² SDR display where the desktop puts SDR white at 203 cd/m², and comes out too dark. By Media3's source, a phone with Android 13 or later and an HDR-capable HEVC encoder keeps the HDR in the proxy instead.
- **Clips of 720p or less have no proxy**, so their preview is as flat as the export. Thumbnails and filmstrips are flat too.

So an HDR clip looks wrong everywhere, and the preview doesn't show what the export will hold.

## Decision
**HDR videos are tone-mapped to SDR in Clipra's own shader, as each decoded frame is drawn.** Everything after that draw (grade, filters, keys, transitions, blending) works on SDR as before. The preview, the export, proxies, reversed copies and stills all use this shader, so they show the same picture.

### 1. The maths is the desktop's, with its constants
1. The signal becomes display light: PQ's EOTF, or HLG's inverse OETF and its OOTF on a 1000 cd/m² display (system gamma 1.2).
2. BT.2020 primaries become BT.709 in linear light. A colour outside BT.709 moves onto its edge, toward the grey of its own luminance.
3. The brightest channel goes through BT.2390's EETF, from a peak of 1000 cd/m² to SDR white at 203 cd/m². The other channels keep their share of it, which keeps the hue.
4. BT.1886's gamma (2.4) encodes the result.

The reference is Kotlin in `core:model`, and the shader is a port of it, as with `ColorMath` and the grade shader. Every source counts as 1000 cd/m²: mastering, HDR10+ and Dolby Vision metadata are not read.

### 2. The transfer is read from the file being decoded
`VideoFrameSource` reads it from the track's format when it sets up the decoder: `KEY_COLOR_TRANSFER`, with the primaries from `KEY_COLOR_STANDARD`. A file that names no transfer counts as SDR, as today.

It is not stored on `MediaAsset`. Projects made before need nothing, and the project file stays as the desktop knows it. Since each file speaks for itself, the SDR proxy or reversed copy of an HDR video is not converted twice.

### 3. One class draws the decoders' frames
`LayerCompositor` and `ReversedFrameSource` each have a program for that today. They will share one class, which picks the program by the file's transfer.
- The HDR program is `highp`, floats and sampler alike (a sampler is `lowp` unless declared otherwise). In `mediump` the same maths was 8 (HLG) and 13 (PQ) levels off on the S9, by the table's measure, and single greys of the ramp were up to 34 off. In `highp` it was 2 off for both.
- SDR clips keep today's program, so their pixels don't change. The HDR program is compiled at the first HDR frame.

### 4. The proxy of an HDR video is drawn by the compositor
- `ProxyGenerator` reads the original's transfer first. SDR videos keep today's path.
- For an HDR video, `LayerCompositor` draws the original at proxy size onto a blank canvas clip, as the preview's canvas is made (`BlankAvc`), with **one picture at each of the original's own frame times** (`FrameTimes`). The timeline's frame rate sets how early a frame may show, so it is taken high enough for the shortest gap between frames (120 in the trial).
- AAC sound is copied from the original (`setTransmuxAudio`). Other sound is encoded to AAC, as today.
- Frame times have to stay the original's: person masks and camera motion are made from the proxy, stored by frame time, and applied to the original in the export. A canvas at a fixed rate, as reversed copies have, would move them.
- Clips of 720p or less still get no proxy. The shader converts them as they play.

### 5. Stills of an HDR file are drawn by the compositor
- This covers thumbnails, filmstrip frames, `Thumbnails.still` and the frame the Cutout board picks a key colour from. When the file they read is HDR, `StillRenderer` draws the frame, at the key frame's time where they take the nearest key frame today. SDR files, HDR videos' new proxies included, are read with `MediaMetadataRetriever` as before.
- The retriever's picture can't be converted afterwards. On Android 10 it is the plain signal, but from Android 11 the system converts HDR frames itself, in its own way (AOSP's `FrameDecoder`). On the Android 17 emulator an HLG grey that should be 142 came out as 64.
- Masks, camera motion and face tracking keep the retriever. They look for shapes, not colours, and mostly read the proxy.

### 6. Files made before the change are made again, for HDR videos only
- The cache notes, per media id, which version of the tone mapping its pictures were made with.
- When a project opens, `MediaImporter.restore` looks at each video without the current version whose original can be read. For an SDR video it only notes the version. For an HDR one it deletes the proxy, the thumbnail, the filmstrip and the reversed copies, notes the version, and makes them again as after a cleared cache. The editor drops the frames of that media it holds in memory.
- While an original can't be read, its old files stay. Home shows a project's old thumbnail until the project is opened.

### 7. Tests
- **JVM:** the maths against colours computed from code values by the desktop's `hdr_tone_map.py`, for every patch and the ramp of both cards. The rule of point 6: HDR made again once, SDR kept, media without its original left alone.
- **Emulator:**
  - The HDR program, fed the signal from an ordinary texture, against the Kotlin maths.
  - 8-bit H.264 copies of both cards with their HDR tags, through a still, the export, the proxy, a reversed clip and a thumbnail. The emulators can't decode 10-bit HEVC, but they decode these and report the tags. They convert every video to RGB with BT.601's matrix, so only the greys and the ramp are held to the expected picture there, and colours are compared from one output to the next.
  - The proxy of a clip with uneven frame times, whose picture starts after its sound, keeps the original's times and sound. The proxy of a portrait clip is upright.
  - Every existing golden image stays as it is.
- **Phone, by hand:** the table above again with the 10-bit cards, plus the thumbnail and a reversed clip. On the S9 every number is at most 5 (`mediump` would give 8 or more). Filmstrip frames read from the SDR proxy are held to the SDR control's filmstrip instead: the S9's retriever reads BT.709 as BT.601 (#201), and even the control's own still is 10 off there.

### Rejected
- **Refusing HDR videos.** It would turn away a person's own recordings.
- **The decoder's tone mapping** (`KEY_COLOR_TRANSFER_REQUEST`). It needs Android 12, not every decoder has it, and the picture depends on the phone.
- **Media3's tone-mapper**, for the proxy or for everything. Its picture isn't the desktop's, and the compositor's own decoders don't go through Media3.
- **Clipra's shader as an effect in Media3's proxy pipeline.** Media3 hands an effect the plain signal only in `HDR_MODE_EXPERIMENTAL_FORCE_INTERPRET_HDR_AS_SDR`, which "will be renamed or removed". It also tells the decoder the video is BT.709 and stores the signal in 8 bits before the effect runs. Read in Media3 1.11.1, not tried.
- **Emptying the whole cache once.** Every SDR proxy would be made again as well, for nothing.

## Consequences
- An HDR clip looks the same in the preview, in the export and on the desktop. Exports stay SDR. HDR editing and HDR export are not part of this.
- **Existing projects change their look** where they hold HDR clips. A grade that made up for the flat picture will be too strong, and a key colour picked from it may need picking again. The release notes have to say so.
- **What was tried before deciding**, with throwaway code:
  - On the S9 the maths in a `highp` shader, on the 10-bit cards decoded by `VideoFrameSource`, came out 1.6 (HLG) and 2.1 (PQ) levels off, by the table's measure.
  - The S9 and the Android 10 and 17 emulators all report both transfers in the track's format.
  - On all three, the proxy of point 4 held all 90 frames of an unevenly timed SDR clip, each at its own time to the microsecond, with the sound copied and SDR BT.709 tags.
- **Speed.** On the S9 the HDR draw took about 6 ms for a 1080p frame and 11 ms for a 4K one, where the plain draw takes 1.5 and 3 ms. Three HDR layers would add about 17 s (1080p) to 30 s (4K) to the 42 s budget export, which took 52 to 61 s of its 120 s. That is an estimate: the build measures it with `BudgetTest` and an HDR clip. If a budget breaks, the maths moves into a lookup texture, as LUTs have.
- **To watch:**
  - A GPU that gives the shader something other than the plain signal. Only the S9's is known. The way out is to sample YUV (`GL_EXT_YUV_target`), as Media3 does.
  - Real recordings. Everything here was measured on test cards.
  - Dolby Vision files, as iPhones record them. None was tried.
- The build updates `docs/product/spec.md` (section 9) and `docs/architecture.md` (section 4). Until it merges, the app behaves as described under Context.
