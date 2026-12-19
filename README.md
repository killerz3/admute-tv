# AdMute TV

<p align="center">
  <img src="https://raw.githubusercontent.com/killerz3/admute-tv/main/docs/cover.png" alt="AdMute TV — silence streaming ads automatically on Android TV with 100% on-device MediaSession + Accessibility detection, Auto-Skip and custom scan boxes" width="100%">
</p>

<p align="center">
  <a href="https://github.com/killerz3/admute-tv/releases/latest"><img src="https://img.shields.io/github/v/release/killerz3/admute-tv?color=black&label=release" alt="Latest Release"></a>
  <a href="https://github.com/killerz3/admute-tv/actions/workflows/build-apk.yml"><img src="https://github.com/killerz3/admute-tv/actions/workflows/build-apk.yml/badge.svg" alt="Build APK"></a>
  <a href="LICENSE"><img src="https://img.shields.io/badge/license-MIT-black" alt="MIT"></a>
  <img src="https://img.shields.io/badge/platform-Android%20TV%208.0%2B-black" alt="Android TV 8.0+">
  <img src="https://img.shields.io/badge/network-0%20permissions-black" alt="Zero network permissions">
</p>

**[Download APK (Latest Release)](https://github.com/killerz3/admute-tv/releases/latest)** · **[Product page](https://folio.kz3.dev/p/admute-tv)** · **[Demo Video (36s)](https://github.com/killerz3/admute-tv/raw/main/docs/admute-tv-demo-vo.mp4)** · **[AGENTS.md](AGENTS.md)** (let an agent build & sideload it)

Automatically mutes or lowers volume on your Android TV when a streaming ad starts, and restores sound cleanly when your show resumes. Everything runs **100% on-device** — no internet permission, no screen capture, no data leaves your TV. One tiny universal APK (no native code) runs on every Android TV.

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

AdMute TV watches for ads the way the TV itself exposes them, with two lightweight on-device detectors that work together:

| Engine | Best for | How it works |
| --- | --- | --- |
| **Media Session Detector** | YouTube for Android TV (also YouTube Kids / Music, Fire TV YouTube) and other players that publish a `MediaSession` | Zero CPU: listens to the active media sessions (via Notification access) and reacts only when playback changes. YouTube content plays with *seek* enabled; every ad (pre-roll, mid-roll, post-roll pod) plays with *seek* disabled, and *seek* comes back the instant your video resumes, so sound returns with **zero dialogue cut off**. Live streams and radio are never treated as ads. |
| **Accessibility Detector** | DRM-heavy apps such as Prime Video, Hulu, Tubi, Peacock, JioHotstar, ZEE5 | Reads on-screen UI text (`Ad 1 of 2`, `Ad · 0:15`, `Sponsored`, `Skip Ad`, or your own custom mute words) through the Android Accessibility API. Never captures pixels, so Widevine DRM video doesn't get in the way. Also powers **Auto-Skip**. |

Using both gives the best coverage. While the Media Session detector reports an ad, an Accessibility miss can never unmute mid-ad.

> **Why no screen OCR anymore?** Up to v1.1.x AdMute also ran continuous ML Kit OCR on screen captures. On real hardware (Xiaomi MiTV, Amlogic) it burned 92–102% CPU and still missed 5 of 6 YouTube ads, because hardware video overlays return transparent frames to screen capture. v1.2.0 replaces it with the Media Session detector, which caught 6 of 6 at zero CPU, and drops ML Kit entirely (the APK went from ~7–20 MB to a single small universal APK).

## The app: a native TV Settings screen

v1.2.0 replaces the old card wall with a minimal, shadcn-style **Zinc-dark** Android TV Settings layout: a one-line header (`● Listening · 3 muted · 1 skipped`, with **Skip Mute** only while an ad is muted), a Left Rail with four categories and grouped rows on the right. Real pill switches, inline segmented controls and stepped sliders all work with the D-pad: **Left / Right** change a slider or segment, **Left** at the start of a row (or on any other row) jumps back to the rail, and **Right** on the rail enters the pane, so focus is never trapped.

| Category | Rows |
| --- | --- |
| **Protection** | Auto-Mute · Accessibility Detector · YouTube MediaSession · Auto-Skip Ads · Playback-Only Guard · Pause for 30 min |
| **Audio** | Audio Action (`Mute` \| `Reduce`) · Reduced Volume (0–50 % slider) · Unmute Delay (1–8 s slider) · Test Mute (2s) |
| **Apps & Rules** | Monitored Apps · Scan Region · Edit Custom Boxes · Custom Mute Words · Ignore Rules · Match Mode · Sensitivity |
| **Activity & System** | Recent Activity · Skip-Mute Overlay · Overlay Corner · Status Toasts · Version |

New quality-of-life features in v1.2.0:

- **Per-app Monitored Apps**: every launchable TV app with a switch (known streaming apps listed first). Switch an app off and neither detector mutes or auto-skips in it. Apps are found through manifest `<queries>` for the TV / phone launcher intents, without the all-packages permission.
- **Recent Activity**: the last 15 ad breaks (time, app, engine, reason, muted duration, and a `Skipped` tag when Auto-Skip pressed the button), kept in memory only, with a **Clear** button.
- **Test Mute (2s)**: plays your current Audio Action (Mute, or Reduce at your level) for two seconds and restores sound, even before any detector is enabled.
- **Pause for 30 min**: releases any mute and stops muting and Auto-Skip until the timer runs out (`Paused (24m left)` in the header), or press **Resume now**.

## Features

- **Auto-Skip Ads** *(on by default)*: presses a ready **Skip Ad** button for you through Accessibility. Countdowns (`Skip in 5`) and non-ad skips (`Skip Intro`, `Skip Recap`, `Skip Credits`, `Skip 10s`…) are never pressed, a bare `Skip` is only pressed while an ad is already detected, and your negative rules always win. Skipped ads are counted in the header (`3 muted · 1 skipped`) and tagged in Recent Activity.
- **Playback-Only Guard** *(on by default)*: Accessibility matches only mute while something is actually playing, so "Ad" tiles on browse / home screens (e.g. JioHotstar's `Ad · Spotify` card) never silence the TV, and leaving a show for the home screen while muted restores sound cleanly.
- **Instant resume + anti-flap**: audio comes back the moment the Media Session detector sees content resume. A re-mute within 15 s of an unmute is treated as the same ad break: silenced again right away, but not counted as a new ad and without another toast. Status toasts are rate-limited (one per 5 s).
- **Scan Region** (for the Accessibility detector):
  - **All Screen** *(default)* — ad labels are read anywhere on screen; the "Ad" matcher already ignores subtitles and ordinary prose. (Saved "Corners Only" / "Full Screen" settings from older versions load as All Screen.)
  - **Custom Boxes** — only ad labels inside your boxes count. Draw up to 6 percentage-based rectangles over a full-screen 16:9 TV guide using only your D-pad remote (works across 720p, 1080p, and 4K).
- **Custom Mute Words + Negative Ignore Rules**:
  - Add custom trigger words/phrases (`Promo`, `Commercial`, `Sponsor`, `Paid Partnership`, `Up Next`, or your own) with whole-word/phrase boundary matching so `Promo` won't trip on `Promotion`.
  - Add **negative words** and **negative full phrases** (e.g. `Ad Astra`, `Skip Intro`, `Recap`) to suppress recurring false positives.
- **Audio Action** (`Mute` | `Reduce`):
  - **Mute** (`ADJUST_MUTE` / `ADJUST_UNMUTE`)
  - **Reduce** — a 0–50 % slider in 5 % steps: lowers the volume to that share of your level and restores the exact volume when the ad ends. **0 %** lowers media volume all the way to 0, ideal for HDMI-CEC / soundbars where mute behaves inconsistently (the old "Lower Volume to 0" setting migrates to Reduce at 0 % automatically).
  - Respects manual mute: if you muted the TV yourself before an ad, AdMute won't unmute over you.
  - Crash-safe: if Android kills AdMute while it is holding a mute, your sound is restored the next time AdMute starts.
  - **Fixed-volume limitation**: some TVs and streamers that pass audio through HDMI-CEC / ARC to a receiver or soundbar report *fixed volume*, and Android then ignores volume and mute changes from apps. AdMute shows a one-line note under Audio Action when your device reports this; there, ads can only be silenced from the soundbar/receiver remote.
- **Skip Mute for the current ad break**:
  - **D-pad remotes: just press Volume Up** (or unmute) while an ad is silenced. AdMute treats it as "Skip Mute", keeps the sound on for the rest of that ad break without re-muting a second later, and mutes the next ad break normally. The **Skip Mute** button in the app does the same.
  - **Optional floating pill** (`Muted · Skip`): a small on-screen indicator while AdMute holds the audio down. It is clickable with a pointer, touch screen, or phone-remote trackpad; on a plain D-pad remote it is a visual indicator only (use Volume Up).
- **Hysteresis & Debounce**:
  - Configurable Accessibility unmute delay (1–8 s slider, **3s** default) bridges black frames between back-to-back ads (`Ad 1 of 2` → `Ad 2 of 2`) without audio blasts. Media Session ad pods are held through buffering between ads automatically.

## Custom Box Editor (D-pad only)

Open **Apps & Rules → Edit Custom Boxes**. The editor fills the screen with a 16:9 guide (10% grid, title-safe outline, and subtitle zone hint). A compact toolbar automatically dodges to the top or bottom edge away from the active box, and the canvas never traps remote focus:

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

Open [**Releases**](https://github.com/killerz3/admute-tv/releases/latest) and download **`admute-tv-<version>.apk`** (no GitHub login or local SDK required). Since v1.2.0 there is **one small universal APK** (about 2 MB, no native code) that runs on every Android TV: ARM32 (Chromecast with Google TV, Fire TV Stick, Mi Box, most TVs), ARM64 (Nvidia Shield, Google TV Streamer) and x86_64 (emulators).

Every release APK is built by GitHub Actions with all unit tests passing, shrunk with R8, signature-verified, and verified to contain **zero network permissions**; the release notes list its size and SHA-256.

### Option B: Build via GitHub Actions or locally

- **GitHub Actions:** Open the [**Actions**](https://github.com/killerz3/admute-tv/actions) tab and download the **`admute-tv-release-apk`** artifact from any green **Build APK** run (`ubuntu-latest`, JDK 17, Gradle 8.11.1).
- **Android Studio / CLI:** Open the repo in Android Studio (Ladybug or newer) with JDK 17 + Android SDK (`compileSdk 35`) and run `gradle testDebugUnitTest assembleRelease`. Output: `app/build/outputs/apk/release/app-release.apk` (signed with your local debug key, so it sideloads directly).

## Sideload onto your TV

1. On your TV, enable **Developer options** (*Settings → Device Preferences → About → click Build 7 times*) and turn on **USB/ADB debugging** (or **Network debugging** on Google TV).
2. From a laptop on the same Wi-Fi network as your TV:

```bash
adb connect <tv-ip>:5555
adb install -r admute-tv-<version>.apk
```

   If an upgrade fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed copy was signed with a different debug key (each CI run, or each machine, can use its own). Run `adb uninstall com.admute.tv` first (this resets AdMute's settings), or keep building locally with the same debug keystore.

3. Launch **AdMute TV** from your Apps row (or *Your Apps & Channels* on Fire TV).

## Setup & Pro tips (ADB)

Open AdMute TV and, under **Protection**, press OK on **YouTube MediaSession** and **Accessibility Detector** to open the right Settings screens. On TV ROMs that hide or bounce those screens (e.g. Xiaomi MiTV), AdMute opens the Settings home and tells you where to go, or you can grant them over ADB:

Enable the Media Session detector (Notification access):

```bash
adb shell cmd notification allow_listener com.admute.tv/com.admute.tv.service.AdMediaSessionListener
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

- **Zero network access**: the built APK has no `INTERNET` or `ACCESS_NETWORK_STATE` permission. `AndroidManifest.xml` strips them as defense in depth, and CI fails the build if either permission ever appears. On-screen text and media-session state are checked in memory and discarded immediately.
- **No screen capture**: AdMute never records or captures the screen. Notification access is used only to read media playback state; notification contents are ignored.
- **Never reads itself**: the Accessibility detector skips AdMute's own screens, and its toasts / pill never contain the word "ad".
- **Nothing leaves the TV**: Recent Activity lives in memory only, and Monitored Apps only lists launcher apps through package-visibility `<queries>`.
- **License**: [MIT](LICENSE)
