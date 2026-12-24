<h1 align="center">ViewZero for Android</h1>

<div align="center">

<img src="assets/viewzero.svg" width="96" alt="ViewZero logo">

![Android 10 or newer](https://img.shields.io/badge/Android-10%20or%20newer-3DDC84?style=flat-square) ![Core: Rust](https://img.shields.io/badge/Core-Rust-B7410E?style=flat-square) ![APK: 9.4 MB](https://img.shields.io/badge/APK-9.4%20MB-8052EF?style=flat-square)

*A lightweight browser for Android, focused on performance and security.*

**Developed by [Murat Mehmeti — infinite667](https://github.com/infinite667)**

[**Download the latest version**](https://github.com/infinite667/ViewZero-Android/releases/latest)

<img src="docs/home.png" width="280" alt="The ViewZero home screen on Android">

</div>

---

This is the Android version of ViewZero, and it is an early version. ViewZero for Windows, Linux and macOS is in the [main repository](https://github.com/infinite667/ViewZero).

## Features

| Feature | Description |
|---|---|
| Ad and Tracker Blocking | Uses EasyList, EasyPrivacy and ViewZero's own rules |
| Fingerprint Protection | Sites get slightly changed pictures and sounds, so that they can't recognise your phone without cookies. Also sends the "do not sell or share my data" signal |
| HTTPS First | Tries the secure address first and warns when a site has none |
| Private Tabs | Behind a PIN or password, with your fingerprint if you want |
| Vault | Keeps your passwords encrypted, and opens with a master password, a PIN or your fingerprint |
| Translation | Happens on your phone. No page text is sent anywhere |
| Reading Mode | Shows only the article |
| Screenshots and Page Recording | Built in. Other apps can't capture ViewZero unless you allow it |
| Tab Previews | Shows a small picture of each open tab. The pictures stay in memory and are never saved |
| Torrents | Downloads magnet links and torrent files, and shares nothing back |
| Suggestions | Shows history, bookmarks and searches as you type |
| Stored data | History, bookmarks, open tabs and site permissions are encrypted with a key from your phone's key store |
| Updates | Looks on GitHub each time it starts, and installs only after you agree |

Extensions, profiles and tab groups are only in the Windows version for now.

## Installation

1. On your phone, download `ViewZero-Android.apk` from the [latest release](https://github.com/infinite667/ViewZero-Android/releases/latest).
2. Open it. Android asks you to allow installs from your browser or file app.
3. The app is not on Google Play, so Google Play Protect may show a warning.

## Building

The screens are plain Java, without Gradle or extra libraries. Ad blocking, HTTPS checks and the Vault are written in Rust, in `core`. The scripts run in Git Bash on Windows.

1. Install a JDK, the Android SDK (platform 36 and build tools 36.1.0), the NDK, and Rust with the three Android targets named in `core.sh`.
2. Make a folder `android-tools` beside this one, with a file `env.sh` that sets `$T` to that folder, and `JAVA_HOME` and `PATH` for the tools. The SDK belongs in `$T/sdk` and the NDK in `$T/sdk/ndk`.
3. Run `sh core.sh`, then `LIBS=core/target KEY=your.jks KEYPASS=password.txt sh build.sh`.

`cargo test` in `core` tests the Rust part. An APK that you build has your own signature, so it cannot update the official one.

## Support ViewZero

ViewZero is free. If you like it, you can [donate with PayPal](https://www.paypal.com/paypalme/muratox667). You get nothing extra for it, and everything keeps working without it.

## Licence

You can read the code and use the official releases for free. You may not copy the code, build on it or share your own version without permission. See the [licence](LICENSE).

ViewZero uses open source parts with their own licences. They are listed in [NOTICE.txt](NOTICE.txt).
