# Universal TV Remote

A fast, zero-dependency native Android TV remote with an Apple TV-style pitch-black OLED glass UI.

## Supported TVs
- **Google TV / Android TV** (Sony BRAVIA, TCL, Mi, Shield, etc.) — official Android TV Remote Protocol v2 (TLS over TCP `6466` remote / `6467` pairing) + optional ADB (`5555`) for power tools, real app icons, mouse cursor, and live Now Playing.
- **Amazon Fire TV / Fire Stick** — ADB over TCP (`5555`).
- **Roku TV / Stick** — ECP HTTP (`8060`).
- **Samsung Tizen TV** — WebSocket (`8002` / `8001`).

## Features
- **Remote Control**: Trackpad (1F swipe/tap, 2F scroll/back, 3F home), classic **D-pad**, and true OS-level **Virtual Mouse + Gyro Air-Mouse** with sensitivity/deadzone/invert/grip tuning.
- **Easy / Big Button Mode** (Seniors & Kids): Large D-pad, big **`MUTE` / `VOL −` / `VOL +`** buttons, plain-English labels, and collapsed advanced tools.
- **Direct HDMI 1–4 Switching**: Tap **Input** on the Remote tab or **Tools → HDMI & TV Inputs**.
- **Auto-Switch Pad by TV App** *(optional in Settings)*: Automatically switches to **D-pad** for streaming apps (YouTube/Netflix/Prime/Hotstar) and **Mouse** for browsers/file explorers.
- **Now Playing Bar**: Dedicated non-truncating live timer pill, Play/Pause icon sync, persists across tab switches.
- **Instant Keyboard**: Auto-opens on TV search/text prompts, with **LIVE** typing and 1-tap **Paste** from phone clipboard.
- **Apps Grid**: Shows real Leanback TV apps (YouTube, Netflix, Prime Video, Play Store, Live TV, plus user apps), fast on-TV icon caching (`unzip -p | base64`) with vector brand fallbacks, unlimited pinning to top, and a single **Show System** toggle.
- **Everyday Tools**: Quick Scenes (Movie Night / Sports / Night / Good Night), **Sleep Timer** with live countdown notification & Cancel button, Picture & Ambient Light Sync, Mirror Screen, Screenshot, Record TV, Power Options, Screensaver, GamePad.
- **Advanced Tools** *(collapsible)*: Gyro Tuning, File Manager (upload/download), All-Type APK Installer (`.apk`/`.apks`/`.xapk`/`.apkm`), Batch App Cleanup, Ad Blocker & DNS Switcher, TV Info, TV Terminal (ADB).
- **Home Screen Widget, Quick Settings Tile & App Shortcuts**: Long-press the launcher icon for **Mute TV**, **Sleep Timer**, **Movie Night**, or **Voice Search**.
- **Smart & Gesture Controls**: Hold-to-talk **Voice Mic**, **Share-to-TV** (`ACTION_SEND`), Auto-pause on incoming call, Shake-to-Mute, Flip-to-Pause, Dual-TV Volume Target routing, and **Backup & Restore** JSON profiles.

## Build (Windows)
Requires **JDK 17+** (tested with JDK 19), Android SDK (`android-34`), and Gradle 8.9.

```powershell
$env:JAVA_HOME = 'C:\Program Files\Java\jdk-19'
$env:ANDROID_HOME = '<path-to-android-sdk>'
gradle assembleDebug --offline --no-daemon
gradle assembleRelease --offline --no-daemon
```

> Release signing reads `keystore.properties` (excluded from Git via `.gitignore`). Back up `keystore/release.jks` and `keystore.properties` safely so future updates can install over existing builds.
