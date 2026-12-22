# Publishing to Google Play

How a Clipra release gets from a GitHub release to Google Play (#78). The Play Console setup (product, AdMob, data safety, content rating) is in `play-console.md`. The performance checks before a release are in `performance.md`.

## 1. The upload key

Play App Signing holds the key that signs the app on users' phones. Clipra signs each upload with its own upload key, which Play checks. A lost upload key can be replaced through Play Console support; the app signing key never leaves Google.

Create the upload key once, on a trusted machine:

```
keytool -genkeypair -keystore clipra-upload.jks -alias upload -keyalg RSA -keysize 4096 -validity 10000
```

The key Play has registered for Clipra is the one Chromis uses too (`CN=Chromis, O=IDCT, C=PL`). Play refuses a bundle signed with any other key. Play Console shows the certificate under App signing > Upload key certificate.

Keep the keystore and its passwords in a password manager and in one offline backup. Never commit them. In Play Console, choose Play App Signing with the key Google generates when the app is created (Setup > App signing).

## 2. Secrets

The release workflow (`.github/workflows/release.yml`) reads these secrets of the GitHub environment "release" (Settings > Environments). The repository is public, so they belong to the environment, not to the repository. Under Deployment branches and tags the environment allows only the branch `main` (Run workflow) and the tags `v*` (releases). A required reviewer is optional: with one, every upload waits for a click.

| Secret | Value |
|---|---|
| `PLAY_SERVICE_ACCOUNT_JSON` | The JSON key of the Google Cloud service account that uploads to Play (below) |
| `CLIPRA_UPLOAD_KEYSTORE` | The keystore, base64-encoded: `base64 -w0 upload.jks` |
| `CLIPRA_UPLOAD_KEYSTORE_PASSWORD` | The keystore password |
| `CLIPRA_UPLOAD_KEY_ALIAS` | `upload` |
| `CLIPRA_UPLOAD_KEY_PASSWORD` | The key password |
| `CLIPRA_PLAY_LICENSE_KEY` | Play Console > Monetize > Monetization setup > Licensing |
| `CLIPRA_ADMOB_APP_ID` | AdMob > Apps > App settings |
| `CLIPRA_AD_UNIT_INTERSTITIAL` | AdMob > Ad units, the export interstitial |

The service account:

1. In the Google Cloud console, pick or create a project and turn on the **Google Play Android Developer API**. Chromis's project and service account work for Clipra too.
2. IAM & Admin > Service accounts > Create service account, without any Cloud roles. Open it, then Keys > Add key > JSON. Keep the file out of the repository.
3. In Play Console, Users and permissions > Invite new users (or open the account, if it is there already), with the service account's email. Under App permissions, add Clipra with "Release to production, exclude devices, and use Play App Signing" and "Release apps to testing tracks". Nothing else is needed. A new account can take some hours before the API accepts it.
4. `gh secret set PLAY_SERVICE_ACCOUNT_JSON --env release < key.json`, then delete the file.

For a release built on your own machine, set the same values as Gradle properties in `~/.gradle/gradle.properties`: `clipraUploadKeystore` (the keystore's path), `clipraUploadKeystorePassword`, `clipraUploadKeyAlias`, `clipraUploadKeyPassword`, `clipraPlayLicenseKey`, `clipraAdMobAppId` and `clipraAdUnitInterstitial`. A release build stops with the name of whatever is missing (`checkReleaseSigning`, `checkReleaseKeys`).

## 3. Versions

A release tagged `v1.2.3` on `main` gives versionName 1.2.3 and versionCode 10203 (major × 10000 + minor × 100 + patch; minor and patch below 100). Play takes each version code once, so a bundle built again for any reason goes out as the next patch.

## 4. Making a release

Publishing a full GitHub release (not a pre-release) runs `.github/workflows/release.yml`. It checks out the tag, runs the unit tests and lint, builds the signed bundle and uploads it with the "What's new" to the production track, for all users at once. Promoting a pre-release to a full release counts as publishing it. The store listing isn't touched.

1. Write the "What's new" in `app/src/main/play/release-notes/<language>/<version>.txt` (such as `1.2.3.txt`), in English and Polish, at most 500 characters each. It is for the people who use the app, and it goes to their update screen as it is: the text of the GitHub release is never sent. `StoreListingTest` checks the limits and the obvious developer details (issue numbers, links, file names). The release stops at once if a language has no notes for the version.
2. Merge to `main` and wait for CI to pass.
3. Publish the release, which creates the tag too: `gh release create v1.2.3 --target main --title "Clipra 1.2.3" --notes "..."`.
4. Watch Actions > Release. When it is green, the version is in Play's review queue. With managed publishing on, it then waits for Publish in Play Console.

The run keeps the `clipra-1.2.3` artifact for 90 days, with `app-release.aab` and `mapping.txt`. The bundle already carries the R8 mapping and the native debug symbols, so Play shows readable crashes without extra uploads.

To retry a failed upload, re-run the workflow run, or use Run workflow on `main` with the tag. When the upload step fails:

- **"Package not found"** or **"The caller does not have permission"**: the service account isn't active yet, or lacks the permissions on Clipra (section 2).
- **"Changes cannot be sent for review automatically"**: something else is pending in Play Console, such as a listing edit or a declaration. Send or discard it there, then retry.
- **"Version code ... has already been used"**: this version was uploaded before, by hand or by an earlier run. Release the next patch.

## 5. Tracks

A GitHub release goes straight to **production**. To try a build from Play first, or to roll it out in steps:

1. Create the release as a pre-release (`gh release create v1.2.3 --prerelease ...`), which uploads nothing.
2. Use Run workflow with the tag and the track `internal`. Internal testing has up to 100 testers and is available within minutes. Check on a phone installed from Play:
   - the first run;
   - an export with both ads;
   - buying Clipra Pro as a license tester (Setup > License testing), then refunding it to see Pro revoked;
   - restoring Pro after reinstalling;
   - an AI model download.
3. Promote it to production in Play Console, where the rollout percentage is set: 10%, then 50%, then 100%. Between steps, watch Android vitals for at least a day: the user-perceived crash rate and ANR rate stay below Play's bad-behaviour thresholds. Halt the rollout if either slips.

Leave the GitHub release a pre-release then. Its version code is spent on every track, so promoting it to a full release would start an upload that Play refuses.

## 6. Store listing

The texts live in `app/src/main/play/listings/<language>/`: `title.txt` (at most 30 characters), `short-description.txt` (80) and `full-description.txt` (4000), in English (`en-US`, the default) and Polish (`pl-PL`). Copy them into Play Console (Grow > Store presence > Main store listing, and Translations for Polish). The listing names only features that are in the app; add new ones as they ship.

The graphics are in `app/src/main/play/listings/<language>/graphics/`:

- the 512 × 512 icon (`en-US` only; Polish shows it too): the Clipra mark (`design/logo/clipra-mark.svg`) on the accent colour, full bleed, since Play rounds the corners. Made by `python scripts/store/graphics.py`;
- the 1024 × 500 feature graphic, one per language: "Privacy first", the three-line promise (no account, no cloud, no watermark) and three app screens captured on a phone;
- per language, eight screenshots for each device type (#282), in the language of the listing: phone (`phone-screenshots`, 1080 × 1920), 7-inch tablet (`tablet-screenshots`, 1440 × 2560) and 10-inch tablet (`large-tablet-screenshots`, 2560 × 1440). Each is a capture of the app under a headline and, apart from the export screen whose headline says it, a "No watermark" badge; together they show the timeline with layers, a clip over a clip, the layers sheet, a person cut out over another clip, text, auto captions, edit by text, effects, audio and the export. `StoreGraphicsTest` checks the count, the sizes and Play's limits.

How the screenshots are made:

1. Build `./gradlew :app:assembleBenchmark` (release code, debug-signed, with x86_64) and install it on emulators: `Pixel_8_API_37` (phone), a Nexus 7 (2013) AVD on API 37 (7-inch, portrait, the phone layout) and `Pixel_Tablet_API_37` (10-inch, landscape, the tablet layout).
2. Copy the stock media into the app's files and add the demo projects ("Weekend in the Tatras", "Tatras vlog", "Over the mountains"; Polish: "Weekend w Tatrach", "Vlog z Tatr", "Nad górami") with their captions, made by a real Auto captions run. Switch the system language per set and use SystemUI demo mode (09:30, full battery and signal, no notifications).
3. Capture each screen with `adb exec-out screencap -p` as `<lang>-<device>-<name>.png` (device `p`, `s` or `t`; the names are in `scripts/store/screenshots.py`).
4. `python scripts/store/screenshots.py CAPTURES` cuts the system bars, frames the screen and writes all six sets (`en-p pl-t ...` limits it to some). The copy is in the script; colours and fonts come from the design tokens and `core/fonts`.

The footage is free stock media, no personal footage: Mixkit clips 42323 (the vlogger), 2213 (waterfall), 51689 (mountain peak), 51502 (rocky coast), 34388 (skatepark) and 34487 (city walk), and the Mixkit track "Just Keep Walking", all under the Mixkit License. The vlogger's English and Polish voiceover is generated (ElevenLabs text to speech), not a recording of a person.

Also in the listing:

- **Category:** Video Players & Editors.
- **Contact email:** the support address shown on the listing.
- **Website:** idct.tech.
- **Privacy policy:** https://idct.tech/clipra/privacy (Polish: https://idct.tech/clipra/prywatnosc), published from `privacy-policy.md` and `privacy-policy.pl.md`. Settings > Privacy policy links to it in the app.

## 7. Before the first production release

- Play Console setup done (`play-console.md`, #66): Clipra Pro, the ads declaration, data safety, content rating, target audience.
- The privacy policy is live on idct.tech (done 31 October 2026); `app-ads.txt` is live too, with the AdMob publisher id.
- The budgets are met on the low-end test phone, the Galaxy S9 (`performance.md`, #77).
- The closed test is complete, if the account needs one.
