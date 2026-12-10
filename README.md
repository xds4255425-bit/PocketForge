# PocketForge — Web to APK

PocketForge is an open-source, Android-first website-to-APK project. It creates a standalone Android application shell that opens a website in Android WebView. APKs are built in GitHub Actions, so the owner can submit a build from a phone without installing Android Studio or an Android SDK locally.

**This release is an MVP foundation, not a claim of feature parity with every mature converter.** It focuses on a reproducible build, clear security boundaries, and a phone-friendly cloud workflow.

## What works

- Enter a website URL, app name, Android package ID, and version.
- Trigger an Android APK build with GitHub Actions (`workflow_dispatch`).
- Build a separate APK artifact for each submitted configuration.
- Download the APK from the Actions run's Artifacts section.
- Android WebView shell with back navigation, loading indicator, safe browsing, no JavaScript bridge, mixed content blocked, and external handling for `mailto:`, `tel:`, and other non-web schemes.
- URL and package-name validation before build.
- CI validation tests for input rules.
- In-app downloads: downloads go through the system DownloadManager, with a "下载列表" page in the app showing progress, pause/resume per download, delete, and opening finished files. New downloads are saved under the real file name from the link; finished files of any type (.apk, .mp4, .txt, .pdf, images, …) open directly from the list, and files saved as `.bin` are recognised by their content.
- File chooser: web pages with a file input can pick files from the device.
- Draggable floating buttons (position is remembered), a "↻ 刷新" button, and reload of the home page on every restart.
- Custom app icon: upload `app-icon.png` to the repo root, pass an `icon_url`, or fall back to the website favicon.
- Hot update and sidebar: the app fetches a remote config (`configs/<package-id>.json`) on every start and every 3 seconds while in the foreground. Changing the start URL, sidebar links, after-sales link, or dock colour in the config takes effect within about 3 seconds, without rebuilding.
- Forced in-app update: after a successful build the workflow publishes the APK to a GitHub Release and writes `latestVersionCode` (the run number) and `apkUrl` into `configs/<package-id>.json`. When an installed app sees a newer version it shows a non-dismissible update dialog; tapping update downloads the APK and opens the system installer for an overlay install, so nobody has to be sent an APK file by hand.
- Admin console and builder page (GitHub Pages, `/docs`): `builder.html` builds a new APK from a form with a real icon upload box; `admin.html` manages apps that are already built — edit the start URL and sidebar links, change the icon and rebuild.

## Phone-only workflow

1. Create a GitHub account and create a new repository from this project (or upload the ZIP contents).
2. In the repository, open **Actions** and enable workflows if GitHub asks.
3. Choose **PocketForge — Build APK**, tap **Run workflow**.
4. Enter:
   - `website_url`: full `https://` URL
   - `app_name`: visible Android app name
   - `application_id`: e.g. `com.example.myportal`
   - `version_name`: e.g. `1.0.0`
   - `icon_url`: optional, leave empty to use `app-icon.png` in the repo root or the website favicon
5. Start the workflow. When it finishes, open the run and download `pocketforge-apk`.
6. Extract the artifact ZIP on Android, tap the APK, and install. Android may ask permission to install from that source.

GitHub's UI wording can vary by app/browser version. The repository must be public for the simplest free Actions setup; private-repository minutes depend on the account plan.

### Easier: builder page and admin console

Enable GitHub Pages for the repo (Settings → Pages → branch `main`, folder `/docs`), then open:

- Builder: `https://<owner>.github.io/PocketForge/builder.html` — fill in the form, upload an icon file, start a build. A classic Personal Access Token with `repo` and `workflow` scopes is needed; it is stored only in the phone browser's localStorage.
- Admin console: `https://<owner>.github.io/PocketForge/admin.html` — list built apps, edit an app's start URL and sidebar links (takes effect after the app restarts), or upload a new icon and rebuild it.

Note: builds use a fixed debug keystore committed in the repo (`android/debug.keystore`), so a newly built APK installs directly over the previous one — no uninstall needed. That keystore is public in the repo, so it must not be used for Play Store or private release signing.

## Build locally (optional)

Requirements: JDK 17, Android SDK platform 35, build-tools 35.0.0, Gradle 8.9+.

```bash
python scripts/validate_input.py \
  --url https://example.com \
  --app-name "My Portal" \
  --application-id com.example.myportal \
  --version-name 1.0.0

python scripts/generate_config.py \
  --url https://example.com \
  --app-name "My Portal" \
  --application-id com.example.myportal \
  --version-name 1.0.0

cd android
gradle --no-daemon assembleDebug
```

Output: `android/app/build/outputs/apk/debug/app-debug.apk`.

## Remote config (hot update)

Each built app fetches `configs/<package-id>.json` from the repo on every start:

```json
{
  "appName": "My Portal",
  "startUrl": "https://example.com",
  "sidebar": [
    { "title": "首页", "url": "https://example.com" }
  ]
}
```

Edit the file (or use the admin console) and restart the app to apply the change. If the config cannot be fetched, the app falls back to the URL baked in at build time and a default sidebar.

## Security and privacy

- The build runner does not download or crawl the target website. The URL is embedded into the app and fetched by the user's Android WebView at runtime.
- Only HTTPS URLs are accepted by default. Do not wrap websites you do not own or have permission to package.
- The generated app does not expose a JavaScript-to-native bridge.
- WebView file access is enabled only for the file chooser; mixed content is blocked; Safe Browsing is enabled where supported.
- No user URL, source website content, or signing key is sent to a PocketForge-operated server. GitHub Actions processes the build in the repository owner's GitHub environment. The admin console and builder page call the GitHub API directly from the owner's browser with the owner's own token.
- This default debug APK is for testing/sideloading. For public distribution, configure your own release keystore in GitHub Actions Secrets and add a release-signing workflow. Never commit keystores or passwords.
- A WebView wrapper is not a full offline copy of a website. It still needs network access and the original site may restrict embedding, login, downloads, camera, microphone, payments, or other capabilities.

## Current limitations

- Android APK only; no iOS, Windows, or macOS outputs. An IPA would also need Apple signing, and installing it requires TestFlight or sideloading.
- A built app's launcher icon cannot be changed remotely; changing the icon requires rebuilding the APK.
- URL wrapper only; local HTML/ZIP import, custom splash screen, camera/microphone permission mediation, push notifications, and app store release signing are not implemented yet.
- Some websites do not work correctly in Android System WebView. Web APIs differ from Chrome desktop and native apps.
- APK build is reproducible from source and workflow, but generated APKs are not yet reproducibly byte-identical because Android toolchain dependency versions can evolve.

## Roadmap

1. Local HTML/ZIP import with path traversal and archive-bomb protection.
2. Splash-screen upload.
3. Multi-site bottom navigation and configurable theme.
4. Camera/microphone permission mediation with explicit prompts.
5. Release signing with user-owned keystore secrets.
6. Build history and project recipe export/import.
7. Optional local build service with authentication, queue, quotas, and isolated workers.

Done already: in-app downloads and download list, file chooser, draggable download button, custom icon (upload / URL / favicon), pull-to-refresh and restart auto-refresh, remote-config hot update, sidebar navigation, admin console and builder page.

## License

MIT. See `LICENSE`.
