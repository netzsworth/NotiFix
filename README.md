# NotiFix - Solve your notification issue on CN Xiaomi devices

NotiFix stops mainland China Xiaomi HyperOS from killing your apps in the background and breaking Firebase Cloud Messaging (FCM), so push notifications arrive on time again.

## Why NotiFix?

<p align="center"><img src="https://i.ibb.co/F4RqYKpQ/Untitled-2.png" alt="NotiFix Banner"></p>

Xiaomi devices running the China-region build of HyperOS are very aggressive about background app management. Even with Google services installed, you may run into:

- FCM connections being dropped, so messages from Telegram, Gmail, Signal, banking apps and others arrive late or never
- HyperOS Powerkeeper restrictions overriding your efforts of keeping the app alive
- System restricting your apps from running in the background

NotiFix finds out what is blocking your notifications and fixes it, either with a foreground service or, with Shizuku, automatically.

## Features

- Automatically watches `MILLET_NO_RESTRICT_APP` and revert them whenever HyperOS overwrite the setting key.
- Keep GMS working in the background, so FCM don't drop connection.
- Optional Shizuku tweaks that aggressively put GMS and your apps in Doze and background restriction whitelist.
- Automatically start in the background after a reboot.
- Debloat your applications with a method that works on Android 17 (and older versions of Android).

## Requirements

- Xiaomi / Redmi device running **HyperOS (China ROM)** (Tested on HyperOS 3/4)
- Google Play Services installed (needed for FCM)
- _Optional:_ [Shizuku](https://shizuku.rikka.app/) for enhanced protection

> Note: Using an up-to-date fork of Shizuku is highly recommended. I recommend [thedjchi's fork](https://github.com/thedjchi/Shizuku), or [Shevery](https://github.com/HmnDev-Tech/shevery)

## Installation

1. Download the latest APK from the Releases page.
2. Install it. You may need to allow installs from your browser or file manager.
3. Open NotiFix and head to the app info, enable "Autostart", then head to "Power" and change Battery saver to "No restrictions".

## Usage

### Standard mode (no Shizuku)

1. Open NotiFix and grant the required permissions.
2. Press the "Start Protection" button.
3. Optionally, you can go to Protected Apps and select the apps you want to keep alive.

### Additional Shizuku tweaks (optional)

Shizuku lets NotiFix apply advanced Doze settings and background restriction policies that aren't available without a PC.

1. Install and start [Shizuku](https://shizuku.rikka.app/) (via Wireless debugging or root).
2. Open NotiFix and tap the "Apply Shizuku tweaks"
3. Grant NotiFix permission in the Shizuku prompt.
4. NotiFix will now apply and maintain protections automatically.

> **Note:** Shizuku tweaks isn't recommended unless your apps still misses notifications with the normal protection measures.

## Todo

- Add support for more CN devices (OPPO, HONOR, Vivo, OnePlus,...)
- More flexible Shizuku mode
- save myself from the horror of UI design

## Contributing

Issues and pull requests are welcome. When reporting a bug, please include:

- Device model
- HyperOS version
- Whether you are using Shizuku
- Steps to reproduce
- ADB Logcat

## Acknowledgements & License

- [Shizuku](https://github.com/RikkaApps/Shizuku) by RikkaApps
- [Canta](https://github.com/samolego/Canta) for application uninstall method that works on Android 17 (Direct API call)

> AI was used in the writing of the code, and most of the code was written by an AI model. This doesn't include the writing of documentation by an AI outside of the code (such as this README), and other assets (such as the app logo). AI generated code is manually reviewed for any mistakes.
