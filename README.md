# BrightnessMinMax

A tiny Android app that fixes a common annoyance of adaptive brightness: **the screen is still too bright in a dark room.**

It uses the ambient light sensor to run a hybrid brightness mode:

- **In the dark** (below a configurable lux threshold) it holds a **fixed minimum brightness** you choose.
- **When it gets brighter** (above a second threshold) it hands control back to the **system's adaptive brightness**.
- Between the two thresholds it keeps whatever mode is currently active (hysteresis), so the screen doesn't flicker back and forth.

## How it works

1. A foreground service listens to the light sensor (`Sensor.TYPE_LIGHT`) only while the screen is on.
2. The lux readings are smoothed with an exponential moving average on a logarithmic scale (`ln(1 + lx)`), which matches how we perceive light and ignores brief shadows or flashes.
3. The smoothed value is compared against two thresholds:
   - `lux < dark threshold` → switch to **manual** brightness and set the chosen minimum level
   - `lux > auto threshold` → switch to **automatic** brightness
   - otherwise → keep the current mode
4. A minimum dwell time of 3 s between switches prevents rapid flip-flopping.
5. Brightness is changed through `Settings.System` (`SCREEN_BRIGHTNESS_MODE` and `SCREEN_BRIGHTNESS`), which requires the **Modify system settings** permission.
6. When the service stops, system adaptive brightness is restored.

## Settings

| Setting | Range | Default | Meaning |
|---|---|---|---|
| Brightness in the dark | 1–255 | 8 | Fixed brightness used in the dark |
| Dark below | 1–50 lx | 8 | Below this, the fixed brightness is applied |
| Adaptive brightness above | 2–100 lx | 15 | Above this, the system takes over again |
| Switching speed | Fast / Medium / Slow | Medium | Averaging time constant: 1 s / 2 s / 4 s |

The auto threshold is always kept above the dark threshold.

## Requirements

- Android 8.0 (API 26) or newer
- A device with an ambient light sensor

## Build

### With GitHub Actions
1. Push the project to a GitHub repository (including `.github/workflows/build.yml`).
2. Open the **Actions** tab and wait for the **Build APK** workflow to finish.
3. Download the `BrightnessMinMax-apk` artifact.

### Locally
```bash
gradle assembleDebug
```
The APK is written to `app/build/outputs/apk/debug/app-debug.apk` (JDK 17 and Gradle 8.9 required).

## Usage

1. Install the APK, open the app and turn on **Enable**. Grant **Modify system settings** when asked.
2. Set the brightness in the dark, the dark threshold and the auto threshold.
3. For reliable operation go to *Settings → Apps → BrightnessMinMax* and set battery usage to **Unrestricted**, and allow auto-start (on devices that have this option).

A low-priority ongoing notification shows the current lux reading and active mode. The service restarts automatically after a reboot or app update if it was enabled.

## Permissions

| Permission | Why |
|---|---|
| `WRITE_SETTINGS` | Change screen brightness and brightness mode |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` | Keep the sensor service running |
| `POST_NOTIFICATIONS` | Show the foreground service notification |
| `RECEIVE_BOOT_COMPLETED` | Restart the service after boot |

## Project structure

```
app/src/main/java/cz/minjas/
├── MainActivity.kt        # Settings UI (switch, sliders, speed choice)
├── BrightnessService.kt   # Sensor listening, smoothing, mode logic, notification
└── BootReceiver.kt        # Restarts the service after boot / app update
```

## License

Add a license of your choice (e.g. MIT) before publishing.
