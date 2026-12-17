# AdMute TV

<p align="center">
  <img src="https://raw.githubusercontent.com/killerz3/admute-tv/main/docs/cover.png" alt="AdMute TV — silence streaming ads automatically on Android TV with 100% on-device Accessibility + OCR and custom scan boxes" width="100%">
</p>

<p align="center">
  <a href="https://github.com/killerz3/admute-tv/releases/latest"><img src="https://img.shields.io/github/v/release/killerz3/admute-tv?color=black&label=release" alt="Latest Release"></a>
  <a href="https://github.com/killerz3/admute-tv/actions/workflows/build-apk.yml"><img src="https://github.com/killerz3/admute-tv/actions/workflows/build-apk.yml/badge.svg" alt="Build APK"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-black" alt="MIT"></a>
  <img src="https://img.shields.io/badge/platform-Android%20TV%208.0%2B-black" alt="Android TV 8.0+">
  <img src="https://img.shields.io/badge/network-0%20permissions-black" alt="Zero network permissions">
</p>

**[Download APK (Latest Release)](https://github.com/killerz3/admute-tv/releases/latest)** · **[Product page](https://folio.kz3.dev/p/admute-tv)** · **[Demo Video (36s)](https://github.com/killerz3/admute-tv/raw/main/docs/admute-tv-demo-vo.mp4)** · **[AGENTS.md](AGENTS.md)** (let an agent build & sideload it)

Automatically mutes or lowers volume on your Android TV when a streaming ad starts, and restores sound cleanly when your show resumes. Everything runs **100% on-device** — no internet permission, no cloud OCR, no data leaves your TV.

Built for **Android TV, Google TV, Nvidia Shield, and Fire TV**, designed from the ground up for a **10-foot D-pad remote**.

## Let an AI agent install it

Paste this into Claude Code, Codex, Gemini CLI, opencode, or Antigravity on a laptop on the same Wi-Fi as your TV:

```text
Follow the AGENTS.md in https://github.com/killerz3/admute-tv and install it on my Android TV
```

---

<p align="center">
  <img src="https://raw.githubusercontent.com/killerz3/admute-tv/main/docs/tv-ui-showcase.png" alt="AdMute TV control panel and D-pad Custom Scan Box Editor" width="100%">
</p>

## Demo Video

- **[Watch / Download 36s Explainer with Voiceover (`docs/admute-tv-demo-vo.mp4`)](https://github.com/killerz3/admute-tv/raw/main/docs/admute-tv-demo-vo.mp4)**
- **[Watch / Download 36s Ambient-Only Cut (`docs/admute-tv-demo.mp4`)](https://github.com/killerz3/admute-tv/raw/main/docs/admute-tv-demo.mp4)**

## How it works

AdMute TV watches for the small ad indicators streaming apps show (such as `Ad 1 of 2`, `Ad · 0:15`, `Sponsored`, `Skip Ad`, or your own custom mute words). Two detection engines cover every kind of streaming app, and you can run both at once:

| Engine | Best for | How it works |
| --- | --- | --- |
| **Accessibility Detector** | DRM-heavy apps such as Prime Video, Hulu, Tubi, Peacock | Reads on-screen UI text through the Android Accessibility API. Never captures pixels, so Widevine DRM video (which screen capture turns black) doesn't get in the way. |
| **Screen OCR Detector** | YouTube for Android TV, Twitch, live TV, and canvas players | Captures downscaled frames via `MediaProjection` and runs bundled offline ML Kit OCR. Scans only the corners (or your custom boxes) by default so subtitles don't cause false mutes. |

Using both gives the best coverage: Accessibility is instant and lightweight where apps expose text, and offline OCR catches everything drawn directly to video/canvas pixels.

## Features

- **Three Scan Modes**:
  - **Corners Only** *(default, subtitle-safe)* — scans the outer 4 corners, leaving bottom-center closed captions untouched.
  - **Full Screen** — scans everywhere on screen for apps that place badges in unusual spots.
  - **Custom Boxes** — draw up to 6 percentage-based scan rectangles over a full-screen 16:9 TV guide using only your D-pad remote (works across 720p, 1080p, and 4K).
- **Custom Mute Words + Negative Ignore Rules**:
  - Add custom trigger words/phrases (`Promo`, `Commercial`, `Sponsor`, `Paid Partnership`, `Up Next`, or your own) with whole-word/phrase boundary matching so `Promo` won't trip on `Promotion`.
  - Add **negative words** and **negative full phrases** (e.g. `Ad Astra`, `Skip Intro`, `Recap`) to suppress recurring false positives.
- **Customizable Audio Actions**:
  - **Full Mute** (`ADJUST_MUTE` / `ADJUST_UNMUTE`)
  - **Lower Volume to 0** (ideal for HDMI-CEC / soundbars where mute behaves inconsistently)
  - **Reduce Volume Only** (drop volume to a configurable % instead of total silence, then restore exact volume when the ad ends)
  - Respects manual mute: if you muted the TV yourself before an ad, AdMute won't unmute over you.
  - Crash-safe: if Android kills AdMute while it is holding a mute, your sound is restored the next time AdMute starts.
  - **Fixed-volume limitation**: some TVs and streamers that pass audio through HDMI-CEC / ARC to a receiver or soundbar report *fixed volume*, and Android then ignores volume and mute changes from apps. AdMute shows a note on the Audio Action card when your device reports this; there, ads can only be silenced from the soundbar/receiver remote.
- **Skip Mute for the current ad break**:
  - **D-pad remotes: just press Volume Up** (or unmute) while an ad is silenced. AdMute treats it as "Skip Mute", keeps the sound on for the rest of that ad break without re-muting a second later, and mutes the next ad break normally. The **Skip Mute** button in the app does the same.
  - **Optional floating pill** (`Muted · Skip`): a small on-screen indicator while AdMute holds the audio down. It is clickable with a pointer, touch screen, or phone-remote trackpad; on a plain D-pad remote it is a visual indicator only (use Volume Up).
- **Hysteresis & Debounce**:
  - Configurable unmute hold delay (2s / 3s / 5s / 8s) bridges black frames between back-to-back ads (`Ad 1 of 2` → `Ad 2 of 2`) without audio blasts.

## Custom Box Editor (D-pad only)

Open **Edit Custom Boxes** from the main screen. The editor fills the screen with a 16:9 guide (10% grid, title-safe outline, and subtitle zone hint). A compact toolbar automatically dodges to the top or bottom edge away from the active box, and the canvas never traps remote focus:

| Button | Action |
| --- | --- |
| **Adjust Box** | Enter Move/Resize mode for the selected box |
| **Add Box** | Place a starter box in the next free corner (up to 6) and jump straight into Move |
| **Next Box** | Cycle between your boxes |
| **Delete Box** | Remove the selected box |
| **Reset** | Revert to saved boxes |
| **Save & Done** | Save changes and switch Scan Mode to Custom Boxes |

While adjusting: **Arrows** move (sky blue) or resize (amber) in 2% steps (5% when held), **OK** toggles Move ↔ Resize, and **Back** returns to the toolbar.

## Download & Build

### Option A: Download prebuilt APK from GitHub Releases (easiest)

Open [**Releases**](https://github.com/killerz3/admute-tv/releases/latest) and download the **one APK that matches your TV** (no GitHub login or local SDK required):

| APK | Size | For |
|---|---|---|
| `admute-tv-<version>-arm64-v8a.apk` | ~6–8 MB | Nvidia Shield, Google TV Streamer, newer 4K TVs |
| `admute-tv-<version>-armeabi-v7a.apk` | ~5–6 MB | Chromecast with Google TV, Fire TV Stick, Mi Box, budget TV sticks |
| `admute-tv-<version>-x86_64.apk` | ~7–9 MB | Android TV emulators / x86 boxes |
| `admute-tv-<version>-universal.apk` | ~10–12 MB | Works on every TV if you're not sure |

Not sure? `adb shell getprop ro.product.cpu.abi` prints your TV's ABI, or just grab **universal**. Every release APK is built by GitHub Actions with all unit tests passing, shrunk with R8, and verified to contain **zero network permissions**; the release notes list each file's SHA-256.

### Option B: Build via GitHub Actions or locally

- **GitHub Actions:** Open the [**Actions**](https://github.com/killerz3/admute-tv/actions) tab and download the **`admute-tv-release-apks`** artifact from any green **Build APK** run (`ubuntu-latest`, JDK 17, Gradle 8.11.1).
- **Android Studio / CLI:** Open the repo in Android Studio (Ladybug or newer) with JDK 17 + Android SDK (`compileSdk 35`) and run `gradle testDebugUnitTest assembleRelease`. Output: `app/build/outputs/apk/release/app-{arm64-v8a,armeabi-v7a,x86_64,universal}-release.apk` (signed with your local debug key, so they sideload directly).

## Sideload onto your TV

1. On your TV, enable **Developer options** (*Settings → Device Preferences → About → click Build 7 times*) and turn on **USB/ADB debugging** (or **Network debugging** on Google TV).
2. From a laptop on the same Wi-Fi network as your TV:

```bash
adb connect <tv-ip>:5555
adb install -r admute-tv-<version>-<abi>.apk
```

   If an upgrade fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed copy was signed with a different debug key (each CI run, or each machine, can use its own). Run `adb uninstall com.admute.tv` first (this resets AdMute's settings), or keep building locally with the same debug keystore.

3. Launch **AdMute TV** from your Apps row (or *Your Apps & Channels* on Fire TV).

## Pro tips (ADB)

Skip the screen-capture confirmation dialog every time Screen OCR starts:

```bash
adb shell appops set com.admute.tv PROJECT_MEDIA allow
```

Allow the optional Skip-Mute floating overlay:

```bash
adb shell appops set com.admute.tv SYSTEM_ALERT_WINDOW allow
```

Enable the Accessibility detector via ADB on TV ROMs that hide the Accessibility menu (preserving any existing services):

```bash
EXISTING=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
SVC="com.admute.tv/com.admute.tv.service.AdAccessibilityService"
if [ -z "$EXISTING" ] || [ "$EXISTING" = "null" ]; then
  NEW_VAL="$SVC"
elif echo "$EXISTING" | grep -Fq "$SVC"; then
  NEW_VAL="$EXISTING"
else
  NEW_VAL="${EXISTING}:${SVC}"
fi
adb shell settings put secure enabled_accessibility_services "$NEW_VAL"
adb shell settings put secure accessibility_enabled 1
```

## Privacy & License

- **Zero network access**: the built APK has no `INTERNET` or `ACCESS_NETWORK_STATE` permission. `AndroidManifest.xml` strips the ones ML Kit's telemetry library would merge in (along with its upload scheduler), and CI fails the build if either permission ever reappears. All OCR and text scanning runs locally in memory and is discarded immediately.
- **Never reads itself**: Screen OCR ignores frames while AdMute's own screens are open, and its toasts / pill never contain the word "ad".
- **License**: [MIT](LICENSE)
