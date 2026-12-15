# Clipra

An Android video editor for phones and tablets. No account, no upload, no watermark: every AI feature (Whisper captions, edit by text, voice cleanup, cutout, face tracking, auto-reframe) runs on the device.

<p>
<img src="design/screens/phone/Main.png" width="200" alt="Home">
<img src="design/screens/phone/Editor.png" width="200" alt="Editor">
<img src="design/screens/phone/CaptionsEdit.png" width="200" alt="Auto captions">
<img src="design/screens/phone/Transcript.png" width="200" alt="Edit by text">
</p>
<p>
<img src="design/screens/tablet/TabletEditor.png" width="816" alt="Tablet editor">
</p>

## Features (v1)

- Projects in 9:16, 16:9, 1:1, 4:5, 4:3, 21:9 and split-screen layouts, HD to 4K, 24 to 60 fps
- A layered timeline where anything can go on any layer, with 16 blend modes, keyframes and speed ramps
- 24 filters (including Mosaic), 24 transitions, rectangle and oval masks with face following, colour grading with LUTs
- Text cards and titles with 11 effects and animations
- Per-clip loudness normalization, noise reduction, on-device AI voice cleanup, ducking and beat markers
- Offline Whisper captions with styles, `.srt` and offline translation; edit the video by deleting words and pauses
- Person cutout, chroma key and auto-reframe
- Background export from original media with H.264, HEVC or AV1
- Free with two ads per export; Clipra Pro (10 PLN, one time) removes them

## Status

Version 0.1.0 is the first release ([Clipra 0.1.0](https://github.com/ideaconnect/clipra/releases/tag/v0.1.0)). Clipra isn't on Google Play yet and the release has no installable files, so for now the app is built from source (see [Build](#build)). The Play release is tracked in [#78](https://github.com/ideaconnect/clipra/issues/78) and [#66](https://github.com/ideaconnect/clipra/issues/66), and the rest of the work is in the [open issues](https://github.com/ideaconnect/clipra/issues), tracked in GitHub Project 6 (ClipraPlan). [docs/plan/ROADMAP.md](docs/plan/ROADMAP.md) is the original plan the issues were made from.

## Build

With JDK 17 and the Android SDK (platform 37) installed, `./gradlew assembleDebug` builds the app for Android 10 and later. [CLAUDE.md](CLAUDE.md) has the test commands.

## Continuous integration

[CI](.github/workflows/ci.yml) runs on every pull request and every push to `main`: the Kotlin style check (ktlint), the debug build, the unit tests and Android lint. Each run attaches the debug APK as `app-debug.apk`, and the test and lint reports when something fails.

Recommended protection for `main` (Settings, Rules, Rulesets, applied to the default branch):

- Require a pull request before merging. Keep the required approvals at 0 while one person maintains the repo, since GitHub doesn't let you approve your own pull request.
- Require the `Build and test` status check to pass, with the branch up to date with `main`.
- Block force pushes and deletion.

## Documentation

- [Design](design/README.md): every screen, flows, tokens and the design system
- [Product spec](docs/product/spec.md)
- [Monetization](docs/product/monetization.md)
- [Architecture](docs/architecture.md)
- [Roadmap](docs/plan/ROADMAP.md)
- [CLAUDE.md](CLAUDE.md): how to work in this repo

## License

Apache License 2.0. See [LICENSE](LICENSE) and [NOTICE](NOTICE). Third-party components are listed in [docs/third-party.md](docs/third-party.md).
