# BrightnessMinMax

A tiny Android app that fixes common annoyances of adaptive brightness:

- **The screen is still too bright in a dark room.**
- **The screen is not bright enough**, either in the dark (the system's level is too dim for you) or in strong light such as direct sunlight.

You choose the fixed brightness levels yourself, so you decide how bright "dark" and "bright" should really be.

It uses the ambient light sensor to run a hybrid brightness mode:

Both the minimum and the maximum are **optional** and can be switched on or off independently. With both off, the app does nothing but leave the system's adaptive brightness in charge.

- **In the dark** (below a configurable lux threshold, optional) it holds a **fixed minimum brightness** you choose.
- **In normal light** (above a second threshold) it hands control back to the **system's adaptive brightness**.
- **In very bright light** (above a third threshold, optional) it holds a **fixed maximum brightness** you choose, e.g. for direct sunlight.
- Between the thresholds it keeps whatever mode is currently active (hysteresis), so the screen doesn't flicker back and forth.

## How it works

1. A foreground service listens to the light sensor (`Sensor.TYPE_LIGHT`) only while the screen is on.
2. The lux readings are smoothed with an exponential moving average on a logarithmic scale (`ln(1 + lx)`), which matches how we perceive light and ignores brief shadows or flashes.
3. The smoothed value is compared against two thresholds:
   - `lux < dark threshold` (if the minimum is enabled) → switch to **manual** brightness and set the chosen minimum level
   - `lux > auto threshold` → switch to **automatic** brightness
   - `lux > bright threshold` (if enabled) → switch to **manual** brightness and set the chosen maximum level; it returns to automatic only after the light drops below 70 % of the bright threshold
   - otherwise → keep the current mode
4. A minimum dwell time of 3 s between switches prevents rapid flip-flopping.
5. Brightness is changed through `Settings.System` (`SCREEN_BRIGHTNESS_MODE` and `SCREEN_BRIGHTNESS`), which requires the **Modify system settings** permission.
6. When the service stops, system adaptive brightness is restored.

## Settings

| Setting | Range | Default | Meaning |
|---|---|---|---|
| Use minimum brightness | on / off | on | Enables the dark zone |
| Brightness in the dark | 0–255 | 8 | Fixed brightness used in the dark |
| Dark below | 0–50 lx | 8 | Below this, the fixed brightness is applied. Adjustable in 0.1 lx steps up to 1 lx, then in whole lux (0 = total darkness only, about 0.1 lx) |
| Adaptive brightness above | 2–100 lx | 15 | Above this, the system takes over again |
| Use maximum brightness | on / off | off | Enables the bright zone |
| Maximum brightness above | 200–20000 lx | 2000 | Above this, the fixed maximum brightness is applied |
| Brightness in bright light | 1–255 | 255 | Fixed brightness used in bright light |
| Switching speed | Fast / Medium / Slow | Medium | Averaging time constant: 1 s / 2 s / 4 s |

A minimum brightness of `0` is allowed. On many devices it is the dimmest possible level, but some devices (especially with OLED screens) may turn the display almost or completely black, so test it before relying on it.

The auto threshold is always kept above the dark threshold, and the maximum brightness is never lower than the minimum.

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
2. Set the brightness in the dark, the dark threshold and the auto threshold. Use the two switches to enable or disable the minimum and the maximum brightness, and set their thresholds and levels.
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
