# Clipra product spec

Clipra is an Android video editor for phones and tablets, competing with Filmora and CapCut. Its promise is in the first-run screen: **no account, no upload, no watermark**. Every AI feature runs on the device with local models. The app is free with two fullscreen ads per export; a one-time 10 PLN purchase (Clipra Pro) removes the ads.

Screens referenced below live in `design/screens/` (see `design/README.md`). The numbers here are the design's numbers; where a value is a product rule it is written as one.

## 1. Principles

1. **On-device only.** Media, transcripts and edits never leave the device. Network is used for three things only: downloading models from their official sources (Wi-Fi only by default), loading ads for free users, and Google Play billing. A project file the person saves (Save project file, section 2) stays on the device until they move it, as an exported video does; Clipra itself sends nothing anywhere.
2. **Generic layers.** A project is a stack of layers L1 (bottom) to Ln (top). Any content (video, photo, text, caption, audio, adjustment) can go on any layer. A higher layer covers lower ones; every layer contributes sound. Layers only have hide, mute and lock; all other settings belong to clips.
3. **Edit on proxies, export from originals.** Preview uses low-resolution proxies; export always renders the original media.
4. **Nothing hidden behind Pro.** Every editing and AI feature is free. Pro only removes ads.
5. **Phone first, tablet first-class.** Every feature works on a phone. Tablets get a landscape three-pane layout, not a stretched phone UI.

## 2. Projects and formats

Screens: `Main`, `NewProject`, `TabletHome`.

- Home shows: New project, quick actions (Auto captions, Text card, Mosaic layout, tablet adds Import from Gallery), on-device AI status with a link to AI models, recent projects with format badge, duration and last edited, and the crown "Pro" entry.
- Auto captions on Home starts a new project: after Create the photo picker opens, and once the picked media brings sound, Auto captions (section 12) opens over the editor. Without sound the editor says to add a clip with sound first.
- Aspect ratios: 9:16 (Reels), 16:9 (YouTube), 1:1 (Square), 4:5 (Feed), 4:3 (Classic), 21:9 (Cinema).
- Layouts ("mosaic" = split screen): Single, Split 2, Split 3, 2×2, 3×3. Each cell is a region clips can be dropped into.
- Resolution: HD 720p, FHD 1080p, 2K 1440p, 4K 2160p. The number is the short side in every ratio; the long side follows the ratio, rounded to an even number. Output size is shown live (for example 9:16 FHD = 1080 × 1920, 16:9 4K = 3840 × 2160, 21:9 FHD = 2520 × 1080).
- Frame rate: 24, 25, 30, 50, 60.
- Background: Black, White, Yellow, Blur. Fills empty space and is the default colour of text cards. Home's Text card and the Text card template make a card in that colour, with black words on White and Yellow and white words on Black; on Blur the card is black. Saved templates keep their own colours.
- Blur fills the empty space of the frame, and of each mosaic cell, with its lowest video or photo on screen, turned and mirrored as the clip is, scaled to cover it and blurred, behind every layer, in the preview and the export alike; where there is none it is black. Across a transition the two clips' fills cross-fade. Videos and photos added to a Blur project are placed whole (Fit) so the fill shows around them; on a colour they cover the frame (Fill).
- Projects autosave continuously. The project format must be versioned. When a save fails, as on a full phone, the edits are kept and tried again every 5 s, and the editor says "Couldn't save your edits. Free up space on the phone and they'll be saved." Close and Back save first (#402). While saves fail, the first Close or Back stays in the editor and says so again; the next one leaves, and the project stays open in the background with its edits and undo history, still tried every 5 s. Opening it from Home brings it back as it was left, Rename on Home renames it along with its kept edits, and deleting it on Home drops those edits. A project kept that way loses its unsaved edits only if the app is closed before there is room.
- A project moves between Clipra apps as a file (#339, ADR 0008). Save project file, in a project's menu on Home (Rename, Duplicate, Save project file, Delete), writes its `project.json` to Download/Clipra as `<project-name>.clipra.json` and says where: "Saved to Download/Clipra as lisbon-weekend.clipra.json". If it can't be saved, Home says "Couldn't save the project file". Only the project goes: its media, imported LUTs, voiceovers and saved text templates stay where they are. Import project, beside Recent on Home, opens the system file picker and adds the picked file as a new project, from this phone, another one or Clipra Desktop. The editor then opens on the Missing media sheet, where Find file relinks each file; the same file (the same fingerprint) only changes the link. A file Clipra can't read is not imported, and Home says "Couldn't read that file"; one from a newer Clipra says "This project is from a newer Clipra. Update the app to open it."
- Videos, photos and sounds shared from another app open in Clipra (#338), as files opened with Clipra Desktop do. Clipra is in the share sheet for one or more of them, of one kind or mixed, and a share opens New project. Create puts the items on the timeline in the order they were shared, as Add media places them: videos and photos one after another on the main layer, sounds on the first free layer above it. An item Clipra can't read is left out, and the editor says "Couldn't read that file"; a share with nothing readable leaves the new project empty. Back on New project returns to the app that shared, and no project is made. The sharing app lets Clipra read its items only while Clipra's screen for the share is open, so Clipra keeps a copy of each item it can't keep access to in its own storage on the phone (the photo picker's and the file picker's items keep their access and are not copied). The same item shared twice is kept once. A copy goes when the last project that uses it is deleted, and a copy no project uses any more, as after an Undo of the share's import, goes when the last open project is closed (voiceovers too, #361); Settings' "Proxies and caches" leaves copies alone, as it leaves voiceovers.

## 3. Editor and timeline

Screens: `Editor`, `Editor--no-clip-selected`, `Editor--after-split`, `TabletEditor`.

- Header: close, project name, format line (`9:16 · FHD · 30 fps · proxies`), Export. The project name and the pencil after it are one button that opens Rename project, the dialog Home uses (#421), as in Clipra Desktop; on the tablet the button takes in the format line under the name. The rename is an edit, so Undo takes it back. An empty name or the current one changes nothing.
- Preview with selection handles on the selected clip. Transport: timecode, play, undo, redo, add keyframe. The tablet's transport: timecode, previous frame, play, next frame, Fit, full screen; a frame step moves the playhead by one frame of the project's frame rate, stopping at 0 and at the end, and stops playback first.
- Narrow windows (#354): no transport text is ever broken or cut. When the timecode and the duration don't fit side by side, the duration goes under the timecode; when two lines don't fit either (a large font), only the playhead's time is shown; when even the time does not fit on one line, no time is shown, as on an 840 dp tablet at 200% font. On the tablet, Fit gives way first. Play stays in the middle. A tablet window narrower than 1200 dp (Material's expanded width class, for which it recommends two panes) shows one pane beside the preview: the inspector, or the rail's place in its stead. Tapping a rail place opens it, tapping the open place again brings the inspector back, and tapping a clip or Speed shows its inspector; adding media from the bin keeps the bin open.
- Timeline: ruler, fixed centre playhead on phone, layers L1 to L6 shown in the design (more can be added), transitions on cuts, linked clips, beat markers on music.
- Main tools (nothing selected): Edit, Paste (only while a clip is copied, #340), Audio, Text, Layers, Filters, Transitions, Captions, Transcript, Color, Cutout, Reframe, Masks, Format.
- Clip tools (clip selected): Split, Speed, Audio, Filters, Mask, Layer, Color, Cutout, Stabilize, Linked, Duplicate, Copy, Cut, Paste (only while a clip is copied), Delete, Crop, Freeze, Reverse, Extract, Replace.
- Quick actions bar (clip selected, phone, #293): a row above the clip tools with Layer order (moves the clip's layer one place up or down), Previous frame, Cut left, Split, Cut right, Next frame and Delete. Split and the cuts are off unless the playhead is inside the clip, at least a frame from its edges; Previous frame and Next frame are always on. The tablet toolbar has Split and Delete already.
- Tablet toolbar: Split, Delete, Duplicate, Copy, Cut, Paste (off while nothing is copied), Speed, Freeze, Stabilize, Detach audio, Linked, Add layer, Adjustment clip, Snap, Ripple, zoom. The tools scroll when they don't fit the window; Snap, Ripple and the zoom stay in view.
- Stabilize (clip tool): smooths out handheld shake on the device. Clipra tracks the camera motion, smooths it and moves each frame onto the smooth path, zooming in just enough that no edge shows. Strength 0 to 100 (default 50) trades smoothness against crop, and the crop is shown. The analysis runs in the background; the clip plays unstabilized until it is ready. An export made before then analyses the clip first, so the video is steadied.
- Editing rules: snapping on by default; ripple delete on by default; split at playhead; cut left and cut right at the playhead (#293): the part of the clip before or after it goes, with the matching parts of its linked clips, as one undo step, and with ripple the rest of the layer closes the gap; trim with handles (dragging a caption's edge keeps every word where it is said, drops the words left outside it, and refuses a drag that would take its last word, #412); drag between layers; drop above the top layer creates a new layer.
- Linked clips: a caption or a sound can be linked to a source clip so they move and get cut together. A split cuts the linked clips across it; one it misses goes with the part it mostly plays in, and a caption part left without words goes (#293). Linked partners of the selected clip are outlined.
- Copy, Cut and Paste (#340): Copy keeps the selected clip together with the clips that Delete would remove with it (its linked sound and captions, with their links and transcripts; a caption goes alone), also on a locked layer. Cut is Copy, then Delete; on a locked layer it changes nothing and the copy kept before stays. Paste puts the copied clip at the playhead and the clips that came with it at the same distance from it, and moves nothing else. Each clip goes on the layer it was copied from when that layer is unlocked and free for its whole length, otherwise on the first such layer above it, otherwise on a new layer on top (also when its layer is gone), so a title or a caption stays above what it was over. If a linked clip would start before 0 s, nothing is pasted. The pasted clips are linked with each other, not with the originals, and keep their transcripts, so they can be edited by text. A pasted clip brings its media back if the media has left the project since the copy (an undone import, a relink to other content). The pasted clip is selected. Each paste is one undo step, and the same copy can be pasted again. What is copied lives while the editor is open; it can't be pasted into another project.
- Undo and redo for every edit.

## 4. Layers, transform and blending

Screens: `Layers`, `Layers--transform`, `Layers--layer-list`, `TabletEditor` (Clip tab).

- Blend modes (16): Normal, Multiply, Screen, Overlay, Soft light, Hard light, Darken, Lighten, Dodge, Burn, Add, Difference, Exclusion, Hue, Color, Luminosity. Opacity 0 to 100%.
- Transform: position X/Y, scale, rotation, crop, flip, fit/fill, reset. Keyframes for transform, opacity and masks.
- Layer list: order (drag), hide, mute, lock, add layer.
- Picture-in-picture is just a scaled clip on a higher layer.

## 5. Speed and animation

Screens: `TabletEditor--speed-tab`, `TabletEditor--animate-tab`.

- Constant speed 0.25×, 0.5×, 1×, 1.5×, 2×, 4×. Pitch is kept.
- Speed ramps: Montage, Hero, Bullet, Flash in, Flash out, Custom.
- Clip animations: In (Fade, Zoom in, Slide up, Spin), Out (None, Fade, Zoom out, Slide down), Loop (Ken Burns, Shake, Pulse).
- In and Out last 0.6 s, or half a shorter clip, until a Length is picked for them (#332): 0.1, 0.3, 0.6, 1, 1.5, 2, 3 or 5 s, those that fit the clip (half of it when it animates both ways, all of it when it animates one way). A length set on the desktop plays and shows as it is, held to at least 0.1 s and at most that room. Saved as the animation's optional `enterUs` and `exitUs`, as on the desktop; a split keeps each length with its animation.
- Freeze frame, reverse.

## 6. Filters

Screens: `Filters`, `Filters--looks`, `TabletEffects`.

- 24 filters plus None, with a strength slider (default 80) and hold-to-compare.
- Looks (13): Vivid, Warm, Cool, Cinematic, Matte, Mono, Noir, Sepia, Vintage, Film, Night, Neon, Pastel.
- Stylized (11): Mosaic, Blur, Glitch, VHS, Grain, Vignette, RGB split, Light leak, Halftone, Duotone, Soft glow.
- Effects stack per clip (tablet shows the stack). Apply to all clips.

## 7. Transitions

Screens: `Transitions`, `Transitions--motion`, `TabletEffects--transitions`.

- 24 transitions plus None, duration 0.1 to 2.0 s (default 0.6), easing (Linear, Ease in-out, Ease out), apply to all cuts, remove.
- Basic (8): Dissolve, Fade black, Fade white, Wipe left, Wipe down, Clock, Iris, Split.
- Motion (9): Slide left, Slide up, Push, Zoom in, Zoom out, Whip pan, Spin, Shake, Cube.
- Stylized (7): Glitch, Flash, Blur, Pixelate, Light leak, Film burn, Ink.

## 8. Masks

Screens: `Masks`, `Masks--rectangle-inverted`, `TabletEffects`.

- Shapes: None (whole clip), Rectangle, Oval. Invert, feather (0 to 40 px), corner radius.
- A mask limits an effect (for example Mosaic over a face).
- Follow face: the mask tracks a face on the device frame by frame. The tracking runs in the background while the project is open, each clip on its own with its own progress and its own note (no face, failed, or the clip changed meanwhile); clips of the same media take turns. It goes on when the Masks screen closes or another clip is picked, and closing the project stops it.
- Manual keyframes for the mask.

## 9. Color

Screens: `Color`, `Color--hsl`, `Color--lut`, `TabletEditor--color-tab`.

- Adjust: Exposure, Contrast, Saturation, Temperature, Tint, Vignette (−100 to +100).
- HSL: 8 hue ranges, each with hue, saturation, luminance.
- LUT: built-in and imported `.cube` files, with strength.
- Before and after split, Auto, Reset, Paste to other clips.
- Adjustment clips: a clip on any layer that grades every layer below it for its duration.
- HDR videos (HLG and PQ, as many phones record them) are converted to SDR, the same way in the preview, the export, thumbnails, filmstrips and the Cutout board, and on the desktop. Exports are SDR. Previews and thumbnails that an older version made of them are made again once, when the project opens.

## 10. Text

Screens: `Text`, `TabletText`.

- Text card: a full-frame clip with a background colour (Black, White, Yellow, Red, Blue, Green, custom) and text.
- Text on any layer over video. Font, weight, alignment, size.
- Effects: None, Outline, Shadow, Glow, Neon, Box, Gradient, Extrude, Glitch, Hollow, Retro, Marker.
- Animation in: None, Typewriter, Fade up, Pop, Slide, Bounce, Wave, Glitch in. Animation out. Each has a Length, as clip animations do (section 5), on the Text board and in the Animate tool.
- Templates: Text card, Title, Lower third, Subtitle, Callout, End credits. Save as template.
- Safe area guides.

## 11. Audio

Screens: `Audio`, `Audio--before`, `TabletAudio`, `TabletAudio--music-selected`.

- Per clip: volume (0 to 200%), fade in, fade out, before and after compare with waveform and loudness readout.
- Loudness normalization per clip: −14 LUFS (Social, YouTube), −16 LUFS (Podcast, voice), −23 LUFS (Broadcast, EBU R128); true peak limited to −1 dBTP.
- Noise reduction: spectral gate for steady hum and hiss, with strength.
- AI voice cleanup on the device: DeepFilterNet 3 (best, about 8 MB) or RNNoise (lite, older devices), with strength.
- Ducking: lower other clips under speech (default −12 dB, range −3 to −24 dB). On a voice it lowers the other clips while that voice speaks; on music it is "Auto-duck under speech", which lowers the music while any other clip speaks.
- Beat markers on music; cuts snap to beats.
- Record voiceover onto the first free layer at the playhead. Detach audio from a video clip to a free layer.
- "Apply to all clips with speech".

## 12. Auto captions

Screens: `CaptionsSetup`, `CaptionsSetup--small-model`, `CaptionsEdit`, `CaptionsEdit--karaoke`, `TabletCaptions`, `TabletCaptions--transcribe-tab`.

- Whisper runs on the device (whisper.cpp). Models: Tiny 78 MB, Base 148 MB (recommended, default), Small 488 MB, Large v3 Turbo (quantized) 574 MB. Choosing a model that is not installed offers "Download N MB and generate".
- Listen to: Main clips, Voiceover, All tracks. Spoken language: auto-detect or pick. Optional translate to English (Whisper translate task).
- Options: highlight each word as it is spoken, remove filler words, put captions on a new top layer.
- Captions are clips on a layer, linked to the source clip they came from.
- Generate does not replace captions on a locked layer, translations included; the setup says "That layer is locked" and turns Generate off. A run whose layer is locked while it transcribes changes nothing and says the same. Import .srt over captions on a locked layer says it too.
- Styles: Clean, Bold pop, Boxed, Karaoke, Minimal. Position Top, Middle, Bottom; size; max 2 lines per caption.
- Editing: tap a word to edit, split, merge with next, words to check (low confidence, underlined), search and replace.
- Export and import `.srt`.
- Offline translation into extra caption languages (language chips), using downloadable language pairs.

## 13. Edit by text

Screens: `Transcript`, `Transcript--fillers-kept`, `TabletTranscript`, `TabletTranscript--nothing-cut`.

- Shows the transcript of clips and voiceover with source and time.
- Cut filler words (um, uh, you know and similar) in one tap; shows how many were found.
- Cut pauses longer than a threshold (0.3 to 2.0 s, default 0.5 s).
- Tap any word or pause to cut or restore it.
- Cuts ripple through every layer so everything after stays in sync.
- Shows new length, number of cuts and time saved; removed ranges show as bands on the tablet timeline.

## 14. Cutout and chroma key

Screens: `Cutout`, `Cutout--chroma-key`.

- Remove background (AI): person segmentation on the device frame by frame, edge refine, hair detail.
- Show behind the subject: the layer below, blur, clear (transparent), colour.
- Chroma key: key colour with eyedropper, similarity, smoothness, spill removal.

## 15. Auto-reframe

Screens: `Reframe`, `Reframe--square-face`.

- Creates a copy of a project in a new ratio (9:16, 1:1, 4:5) with a crop window that follows the subject.
- Follow: Subject, Face, Fixed. Camera motion from smooth to quick. Keep titles and captions inside the frame.
- On a Blur project, a video or photo shown whole as it was added (Fit at scale 1, not moved or turned, without transform keyframes, outside a mosaic cell) is cropped and follows like one that covers the frame; in the copy it covers the frame (Fill). A Fit clip the user scaled, moved or turned keeps its place, and so does a Fit clip on a colour background.
- The crop path can be adjusted later with keyframes.

## 16. Export

Screens: `Export`, `Export--4k-hevc-high`, `ExportProgress`, `ExportProgress--paused`, `ExportProgress--finished`, `ExportDone`, `TabletExport`.

- Resolution 720p, 1080p, 2K, 4K. Frame rate 24 to 60. Codec H.264 (plays everywhere), HEVC (smaller), AV1 (smallest, only if the device has an encoder; otherwise shown disabled with "Not on this phone").
- Quality: Smaller, Recommended, High. Captions: Burn in, Separate `.srt`, Off.
- Custom bitrate: a switch under Quality. While it is on, no preset is selected and a field takes the video bitrate in Mbps, 0.5 to 200, in the locale's number format (a comma or a dot). It starts from the bitrate shown when it is turned on, to one decimal, and stays the same whatever the resolution, frame rate and codec. Tapping a preset, or turning the switch off, goes back to a preset. The project keeps it as the optional `customMbps` of its export settings, as the desktop does, beside the preset under it; a value out of range is kept as stored and held within 0.5 to 200 for the export. Settings' export defaults have no custom bitrate, since a bitrate that stays the same at every resolution does not follow the project's format.
- Export to Gallery keeps the chosen settings in the project, and the next Export starts from them. Later edits, Undo and Redo included, leave them as they are.
- Also save: cover `.jpg`, project `.otio` (phone); captions `.srt`, audio-only `.m4a`, thumbnail `.jpg`, project `.otio` (tablet).
- Estimated size. Base H.264 bitrates at 30 fps: 720p 7.5, 1080p 12, 1440p 24, 2160p 45 Mbps. Multipliers: frame rate above 30 ×1.5; quality ×0.6 / ×1 / ×1.6; HEVC ×0.6; AV1 ×0.5. Size = bitrate × duration / 8 + about 1.3 MB of audio, with the custom bitrate in place of the preset's when it is on.
- 4K needs a 2160p hardware encoder; the app checks before export.
- Export renders from original media and keeps running in the background with a notification. Pause, resume, cancel.
- When done: Saved to Gallery screen with play, Share, Open Gallery, Back to editing.
- Free users see two ads per export (section 17).

## 17. Ads and Clipra Pro

Screens: `AdStart`, `AdFinish`, `Pro`, `Pro--owned`, `TabletAd`, `TabletPro`; flow `screens/flows/export-with-ads.png`. Full rules in `monetization.md`.

- Two fullscreen interstitial ads per export for free users: one when the export starts, one when it finishes.
- Clipra Pro: a one-time 10 PLN purchase through Google Play that removes the ads on every device signed in to the same Google account. Not a subscription. Restore purchase available.
- Entry points: crown "Pro" on Home (phone) and "Go Pro · 10 PLN" on tablet Home, the notice under the Export button, the card on the Saved screen.
- Ad privacy choices are reachable from the Pro screen (and settings).

## 18. AI models

Screens: `Models`, `Models--tiny-downloaded`, `Onboarding`.

- Lists Whisper models, voice cleanup models and offline translation pairs with size and state (Get, Installed, Built in, Default).
- Shows total storage used by speech and voice models.
- Download on Wi-Fi only (default on). Every model runs on the phone's CPU for now, so the screen has no NPU or GPU switch (#305).
- Face and subject tracking models are built into the app.
- Models come straight from their official sources: Whisper from the whisper.cpp project on Hugging Face, DeepFilterNet 3 from its GitHub repository, translation models from Mozilla's Firefox Translations registry. Each file is checked before use.
- Sizes are real: before a download, the size of the official file; once installed, the size of the files on disk. They are shown in decimal units, as Android's storage settings count them (1 MB = 1,000,000 bytes), so Whisper Base shows 148 MB. The sizes in the design are placeholders.

## 19. First run

Screen: `Onboarding`.

- Promise: No account. No upload. No watermark.
- Three on-device highlights: captions and editing by text offline, voice cleanup, face blur and reframing.
- Choose what to download now (Whisper Base and DeepFilterNet 3 preselected, Whisper Small optional) with the total size; skip is allowed.
- Ad consent (where required by law) is collected with Google's consent form after onboarding, before the first ad request.

## 20. Tablet

Screens: all `Tablet*` boards.

- Landscape layout: tool rail (Media, Audio, Text, Effects, Transitions, Captions), a library panel, the preview, an inspector, and a full-width timeline with layer headers.
- Inspector tabs for a clip: Clip, Color, Audio, Speed, Animate.
- Home combines the project grid with an inline New project panel.

## 21. Settings

- Language: System (default), English, Polski, in a section of its own above Export defaults; English and Polski are named in their own language, as on the desktop. A choice applies at once, without a restart: the screen comes back in that language with nothing open lost. System follows the phone's language. On Android 13 and later Clipra is also on the system's per-app language page with English and Polski, and that page and Settings show the same choice. On Android 10 to 12 the choice reaches Clipra's screens only: the notifications (export, Auto captions, model downloads) and the names Clipra gives picked photos and videos and recorded voiceovers keep the phone's language. Import .srt reads a file without a byte order mark in the legacy encoding of the phone's language, whatever Clipra's (#337).

## 22. Out of scope for v1

- Cloud sync, accounts, collaboration, stock media libraries.
- Desktop or iOS versions.
- Subscriptions. The only purchase is Clipra Pro.
