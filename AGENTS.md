# AGENTS.md — build, sideload, and configure AdMute TV

This file is written for an AI agent (Claude Code, Codex, Gemini CLI, opencode,
Antigravity — anything with a shell) that has been told:

> Follow the AGENTS.md in https://github.com/killerz3/admute-tv and install it on my Android TV

Work through the phases in order. Each step is **AUTO** (do it, no need to ask)
or **ASK** (you cannot know the answer; stop, ask the user, then continue).
Verify each step before moving on.

Three rules that override anything else you infer:

1. **Never overwrite existing Accessibility services.** Always read
   `enabled_accessibility_services` first and append our component with `:` so
   the user's existing services keep working.
2. **Never install an unverified APK.** Either download the matching APK from the
   latest GitHub Release of `killerz3/admute-tv` (built and network-permission-verified
   by CI; preferred when Android SDK isn't local) or build locally with Gradle,
   JDK 17 and the Android SDK (compileSdk 35).
3. **Never change TV permissions the user didn't approve.** Enabling
   Accessibility, persistent screen capture (`PROJECT_MEDIA`), and optional
   Skip-Mute overlay (`SYSTEM_ALERT_WINDOW`) each require a clear yes.

What you are installing: **AdMute TV** (`com.admute.tv`), an open-source,
100% on-device Android TV app that automatically mutes or lowers volume when
streaming ads appear, using Accessibility text scanning + offline ML Kit OCR,
with D-pad Custom Scan Boxes, Custom Mute Words, Negative Ignore Words/Phrases,
and an optional Skip-Mute overlay.

---

## Phase 0 — Preconditions (AUTO, ASK only on failure)

| Requirement | How to check | If missing |
|---|---|---|
| Same LAN as TV | Machine must be on the same Wi-Fi/LAN as the Android TV | ASK: if running on a remote cloud VM without LAN access to the TV, stop and tell the user to run Phases 2–4 from their laptop. |
| `adb` (Android Platform-Tools) | `adb version` | AUTO: install via system package manager (`brew install android-platform-tools`, `apt install adb`, or Android Platform-Tools zip). Re-check `adb version`. |
| APK source | Either `gh auth status` (to grab the latest GitHub Release APK) OR local JDK 17 + Android SDK (`ANDROID_HOME`) on x86_64 Linux / macOS / Windows | Note: ARM64 (`aarch64`) Linux cannot run Google's x86_64 `aapt2` out of the box — prefer downloading the GitHub Release APK on ARM64 Linux. If `gh` is unavailable, the user can download the APK from https://github.com/killerz3/admute-tv/releases/latest in a browser. |

---

## Phase 1 — Get the right APK for the TV's CPU (AUTO)

Releases ship four small, R8-shrunk APKs (all signed, all verified by CI to have zero network
permissions):

| Asset | For |
|---|---|
| `admute-tv-<TAG>-arm64-v8a.apk` | Nvidia Shield, Google TV Streamer, newer 4K TVs |
| `admute-tv-<TAG>-armeabi-v7a.apk` | Chromecast with Google TV, Fire TV Stick, Mi Box, budget sticks |
| `admute-tv-<TAG>-x86_64.apk` | Android TV emulators / x86 boxes |
| `admute-tv-<TAG>-universal.apk` | Any TV (fallback when unsure) |

Pick the ABI from the TV itself. If you are already connected (Phase 2 steps 1–2), read it now;
otherwise use `universal`, or come back after connecting:

```bash
ABI=$(adb -s <TV_IP>:5555 shell getprop ro.product.cpu.abi 2>/dev/null | tr -d '\r')
case "$ABI" in
  arm64-v8a|armeabi-v7a|x86_64) ;;
  *) ABI=universal ;;   # unknown, x86, or not connected yet
esac
echo "Using ABI: $ABI"
```

Note: many 64-bit TV chips run a 32-bit Android userspace and report `armeabi-v7a`; that is
expected, so trust `ro.product.cpu.abi` rather than the chip name.

### Option A: Download from the latest GitHub Release (fastest, no Android SDK needed)

```bash
mkdir -p /tmp/admute-tv-apk
TAG=$(gh release view --repo killerz3/admute-tv --json tagName --jq .tagName)
gh release download "$TAG" --repo killerz3/admute-tv \
  --pattern "admute-tv-${TAG}-${ABI}.apk" --dir /tmp/admute-tv-apk --clobber
APK=/tmp/admute-tv-apk/admute-tv-${TAG}-${ABI}.apk
ls -lh "$APK"
```

If that pattern matches nothing (an older release), fall back to `--pattern 'admute-tv-*-universal.apk'`
and then to `--pattern '*.apk'`. You can also cross-check the file against the SHA-256 table in the
release notes (`sha256sum "$APK"`).

### Option B: Build locally (macOS, Windows, or x86_64 Linux with JDK 17 + Android SDK)

```bash
git clone https://github.com/killerz3/admute-tv ~/admute-tv
cd ~/admute-tv
gradle testDebugUnitTest assembleRelease
ls -lh app/build/outputs/apk/release/
APK=app/build/outputs/apk/release/app-${ABI}-release.apk
```

`assembleRelease` produces `app-{armeabi-v7a,arm64-v8a,x86_64,universal}-release.apk`, R8-shrunk and
signed with the local debug key so they sideload directly.

Verify `$APK` exists and is non-empty before moving to Phase 2 (use it as `<PATH_TO_APK>`).

---

## Phase 2 — Connect to the Android TV and sideload (ASK for TV IP, then AUTO)

1. **ASK** the user for their TV's local IP address (Settings → Network & Internet) and confirm **Developer options → USB/ADB debugging** (or **Network debugging** on Google TV / Fire TV) is enabled.
2. **AUTO**: connect and verify authorization:

```bash
adb connect <TV_IP>:5555
adb devices
```

If `adb devices` shows `unauthorized`, **ASK** the user to click **Allow** on the TV's "Allow USB debugging?" prompt, then re-run `adb devices` until it shows `device`.

3. **AUTO**: install (or upgrade in place with `-r`):

```bash
adb -s <TV_IP>:5555 install -r <PATH_TO_APK>
```

If the upgrade fails with `INSTALL_FAILED_UPDATE_INCOMPATIBLE`, the installed copy was signed
with a different debug key (CI runs and different machines can use different debug keystores).
**ASK** before uninstalling, since it resets AdMute's settings, then:

```bash
adb -s <TV_IP>:5555 uninstall com.admute.tv
adb -s <TV_IP>:5555 install <PATH_TO_APK>
```

(Or keep building locally with the same debug keystore.)

Verify installation:

```bash
adb -s <TV_IP>:5555 shell pm path com.admute.tv
```

---

## Phase 3 — Optional ADB permission setup (ASK which options they want, then AUTO)

Ask the user which of these one-time convenience grants they want applied over ADB (all are optional and reversible):

1. **Enable Accessibility Detector** (recommended — works on DRM apps like Prime Video, Hulu, Peacock, Tubi, even on TV ROMs that hide Accessibility settings):

```bash
EXISTING=$(adb -s <TV_IP>:5555 shell settings get secure enabled_accessibility_services | tr -d '\r')
SVC="com.admute.tv/com.admute.tv.service.AdAccessibilityService"
if [ -z "$EXISTING" ] || [ "$EXISTING" = "null" ]; then
  NEW_VAL="$SVC"
elif echo "$EXISTING" | grep -Fq "$SVC"; then
  NEW_VAL="$EXISTING"
else
  NEW_VAL="${EXISTING}:${SVC}"
fi
adb -s <TV_IP>:5555 shell settings put secure enabled_accessibility_services "$NEW_VAL"
adb -s <TV_IP>:5555 shell settings put secure accessibility_enabled 1
```

2. **Persistent Screen OCR permission** (recommended for YouTube TV / live streams — skips the "Start recording or casting?" dialog every time Screen OCR starts):

```bash
adb -s <TV_IP>:5555 shell appops set com.admute.tv PROJECT_MEDIA allow
```

3. **Allow optional Skip-Mute Floating Overlay** (only needed if the user wants the floating on-screen "Skip Mute" pill; it is clickable with a pointer / touch / phone-remote trackpad, while D-pad users skip by pressing Volume Up):

```bash
adb -s <TV_IP>:5555 shell appops set com.admute.tv SYSTEM_ALERT_WINDOW allow
```

---

## Phase 4 — Launch and verify on the TV (AUTO)

Launch AdMute TV on the TV screen:

```bash
adb -s <TV_IP>:5555 shell am start -n com.admute.tv/.ui.MainActivity
```

Confirm with the user that **AdMute TV** opened on their TV showing **Listening** (or ready to start **Screen OCR**), and remind them they can customize:
- **Scan Mode**: Corners Only, Full Screen, or **Custom Boxes** (D-pad full-screen box editor)
- **Mute Words & Ignore Rules**: Custom mute words + negative words and negative full phrases
- **Audio Action**: Full Mute, Lower to 0 (CEC/Soundbar), or **Reduce Volume** (customizable %)
- **Skip Mute**: press **Volume Up** on the remote during a silenced ad to keep sound on for the rest of that ad break; the optional floating pill is clickable with a pointer / touch / phone-remote trackpad and is otherwise a visual indicator

If the Audio Action card says the TV reports **fixed volume** (common with HDMI-CEC passthrough
to a soundbar/receiver), tell the user Android ignores app volume changes there, so AdMute
cannot silence ads on that output.
