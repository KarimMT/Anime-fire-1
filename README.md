# Anime Fire — native Android (Kotlin + Jetpack Compose)

Package / applicationId: `com.animefire.km` · MVVM + clean layers · Gradle Kotlin DSL · minSdk 24 · targetSdk 35

## Build
**Android Studio:** open this folder → let it sync (it downloads Gradle 8.9 + dependencies) → Run, or `Build > Build APK(s)`.
If the `gradlew` scripts are missing, Studio uses `gradle/wrapper/gradle-wrapper.properties`; from a terminal run `gradle wrapper` once.

**CLI (JDK 17 + Android SDK):**
```
gradle assembleDebug      # app/build/outputs/apk/debug/app-debug.apk
gradle assembleRelease    # app/build/outputs/apk/release/app-release(-unsigned).apk
gradle bundleRelease      # app/build/outputs/bundle/release/app-release.aab
```
**GitHub Actions:** push to a repo; `.github/workflows/build.yml` builds and uploads all artifacts.

## Backend
Set `AF_DB_URL` to your Firebase Realtime Database address (`https://<project>-default-rtdb.firebaseio.com`),
as an environment variable locally or as a repository secret for GitHub Actions. Protect the database with
security rules: the address can be read from any built APK.

## Release signing
An unsigned release APK cannot be installed ("App not installed as package appears to be invalid"). CI therefore always signs it.
For a permanent key (required to update installed copies), create it once:
`keytool -genkeypair -keystore release.jks -alias animefire -keyalg RSA -keysize 2048 -validity 10000`
then add repository secrets `AF_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `AF_KEYSTORE_PASSWORD`, `AF_KEY_ALIAS`, `AF_KEY_PASSWORD`. Keep the keystore backed up: losing it means users must uninstall to update.
Without the secrets CI signs with a throwaway key (installable, but not updatable over other builds).
Locally you can set `AF_KEYSTORE_PATH`, `AF_KEYSTORE_PASSWORD`, `AF_KEY_ALIAS`, `AF_KEY_PASSWORD`.

## Layout
- `data/` Firebase Realtime Database REST repo (same backend as the original), offline disk cache, DataStore user store
- `domain/` sorting / sections / seasons / feed logic
- `presentation/` `AppViewModel` (settings, favorites, history, progress, notifications feed)
- `ui/` Compose screens: Home, Catalog, List+filters, Detail, Episodes, Watch (Media3 player), Favorites/History/Downloads, dialogs
- `work/` WorkManager new-episode notifications

## v1.1 — Chromecast + stronger player
- **Chromecast** (Default Media Receiver, no registration): Cast icon in the player top bar; position is handed over to the TV and back. Needs Google Play Services; the icon is hidden otherwise.
- **Player**: audio-track and embedded-subtitle selection, subtitle size/outline, screen lock, long-press = 2x, resize modes (fit/zoom/stretch), auto-retry on network errors, decoder fallback, browser User-Agent + cross-protocol redirects, bigger buffer, audio focus / pause when headphones unplug.
- **Size**: only `ar`/`en` resources are packaged (`resourceConfigurations`); R8 + resource shrinking stay on. Check the "APK size" line in the CI summary (target 10–20 MB).

## Fonts
The bundled font is DejaVu Sans Regular (`assets/fonts/AppFont-Regular.ttf`); the system font is the fallback.

## MEGA
`mega.nz/file/ID#KEY` (and `/embed/`, old `#!ID!KEY`) links play inside the app: `data/Mega.kt` asks the MEGA API for the storage URL and decrypts the stream (AES-CTR) on the fly, with seeking. Limits: no Chromecast, no in-app download (opens the browser), folder links unsupported, MEGA's daily transfer quota applies.

## Downloads when no direct link is found
- **External download:** the page opens in an app of your choice (ADM / IDM are listed first, then every browser).
- **Internal download:** the page opens in an in-app browser (`ui/InAppBrowser.kt`); the moment its download button starts a file, the download is taken over by the in-app downloader (cookies / referer kept, pause / resume works) and appears in "تحميلاتي".

## Hosts
Direct extraction (watch + download): MEGA (decrypted on the fly), Gofile (guest token), Uqload / mp4upload / Streamtape / Dood / Ok.ru / Google Drive / MediaFire and packed-JS players. Hosts behind a bot check (workupload) or a JS-generated link (VikingFile) go through the in-app browser / external download manager.

## Episode titles, arcs and fillers
Each episode (`episodes/<animeId>/<episodeId>`) can carry three optional fields set from the admin panel (`admin.html`):
`title` (episode title), `arc` (arc name, shown as a header above the arc's episodes) and `filler: true` (badge + a "hide fillers" toggle in the episode list).

## anime3rb.com
Any anime3rb page (episode, movie ... — every page except the home, title/genre lists and account pages) added as a server is resolved at play/download time (`Extractors.parseAnime3rb`):
the page's signed `/download/<uuid>?expires=..&signature=..` links are read together with their quality and size.
- **Player:** a quality button (top bar + settings) and quality chips under the player list every quality (1080p, 1080p HEVC, 720p, 480p).
  Switching keeps the position. The last choice is the default for the next episode; otherwise H.264 1080p is used.
- **Download:** pressing "تحميل" on such a server opens a window with the available qualities (with sizes), then the usual internal/external choice.
  The quality is stored in the download's source (`...#q=720p`), so a paused download resumes from the same file.
When a page offers several translations ("ترجمة ..."), each quality is labelled "<translation> · <quality>".
Links expire within hours, so only the page URL is stored and the links are fetched again on every play / download.
