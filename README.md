# Govee Light Control

Native Android app that discovers and controls a Govee light: power, brightness, and color.

The app prefers Govee's official local LAN API. If a device is not reachable on LAN, it falls back to the official Govee Developer cloud API. The API key is entered in the app and stored only on the phone. No secrets are hardcoded.

## Control paths

### LAN (preferred)

Official guide: https://app-h5.govee.com/user-manual/wlan-guide

- Phone and light must be on the same Wi-Fi / LAN.
- In Govee Home, open the device, go to Settings, and turn on **LAN Control**. If the switch is missing, power-cycle the light and wait up to about 30 minutes.
- Discovery sends the official `scan` message to multicast `239.255.255.250:4001`. Replies are read on UDP port `4002`.
- Control commands (`turn`, `brightness`, `colorwc`, `devStatus`) go to the device IP on UDP port `4003`.
- Brightness is 1–100. RGB color uses `colorwc` with `colorTemInKelvin` set to `0`. Color temperature uses 2000–9000 K.

If multicast discovery fails, enter the light's LAN IP and tap Discover again. The same official scan and control packets are used.

### Cloud fallback

Official docs: https://developer.govee.com/

- Apply for an API key in Govee Home: profile → Settings → **Apply for API Key**.
- Paste the key into this app and tap **Save key**. Generating a new key invalidates previous keys for the account.
- Device list: `GET https://openapi.api.govee.com/router/api/v1/user/devices`
- Control: `POST https://openapi.api.govee.com/router/api/v1/device/control`
- State: `POST https://openapi.api.govee.com/router/api/v1/device/state`
- Header: `Govee-API-Key`

Cloud control uses the documented capabilities `powerSwitch`, `brightness`, `colorRgb`, and `colorTemperatureK`.

## Build the debug APK

Requirements: JDK 17+ and an Android SDK with platform 35 and build-tools 35.

```bash
./gradlew assembleDebug
```

The APK is written to:

`app/build/outputs/apk/debug/app-debug.apk`

## Install

Enable USB debugging or copy the APK to the phone, then:

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Or open the APK on the phone and allow install from that source.

## Use

1. Connect the phone to the same Wi-Fi as the Govee light.
2. Optionally save a Govee API key for cloud fallback.
3. Tap **Discover**.
4. Select a device, then use On/Off, brightness, color, or color temperature.
