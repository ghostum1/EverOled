# OledGuard

Android app that protects OLED screens from burn-in. It draws dark rounded zones
over static UI elements (tabs, navigation bars, button panels) in the apps you
choose — TikTok, YouTube Shorts, or any other app.

Source: [github.com/ghostum1/OledGuard](https://github.com/ghostum1/OledGuard)

## Features

- Per-app overlay configurations with 40 elements each
- Full-screen element editor: drag to move, corner handle to resize
- Global and per-element dimming
- Overlay hides automatically while the keyboard is open
- Compatibility mode (UsageStats-based detection) for MIUI, HyperOS and ColorOS
- Material 3 dark UI, English and Russian localization
- Survives reboots (foreground service is restored automatically)
- Works with cutouts, landscape, foldables and tablets

## Permissions

| Permission | Why |
|---|---|
| Display over other apps | Draws the overlay |
| Accessibility service | Detects which app is in the foreground |
| Usage access (optional) | Compatibility mode only: polls the active app when accessibility events don't arrive |
| Notifications | Shows the required foreground-service notification |
| Receive boot completed | Restores protection after a reboot |

The accessibility service listens to window changes and reads only the package
name of the active window. The window-content capability is required by the
Android API to query the active window; screen content is never read, stored or
transmitted.

## Build

```bash
./gradlew :app:assembleDebug
```

Requirements: JDK 17, Android SDK 35.

## Notes for OEM ROMs

Some vendors (Xiaomi/MIUI, Huawei/EMUI, Samsung) aggressively kill background
services. If protection stops after a while, allow OledGuard to run in the
background and disable battery optimization for it in system settings.

