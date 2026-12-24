<div align="center">

<img src="docs/images/icon.svg" width="112" alt="A bug wrapped in burial linen, with its head and legs already out and a terminal prompt awake on its belly">

# ADB Lazarus

**Wireless adb that comes back by itself.**<br>
After a reboot, after a wifi change, and when the phone gets a new address.

[Download](https://github.com/nebulosa/android-adb-lazarus/releases/latest) · [Set up](docs/setup.md) ·
[Remote access](docs/remote-access.md) · [How it works](docs/how-it-works.md)

<p><picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/images/hero-dark.svg">
  <img src="docs/images/hero-light.svg" width="760" alt="On the phone, a reboot or a new wifi switches debugging off and the app switches it back on. On the computer, the phone has a new address and port, and the watcher finds it">
</picture></p>

</div>

Android switches wireless debugging off at every reboot and every wifi change. When it comes back, the port
is another one, and often the address too, so someone has to pick the phone up. ADB Lazarus does it instead:
a small app on the phone, and a script on your computer. No root, no ads, no analytics.

## Features

- **Works before the first unlock.** A reboot at night does not need you in the morning.
- **Finds the phone again.** The watcher looks for it on your network and checks its serial number.
- **Hard to stop.** Several independent triggers, made for phones that like to stop apps.
- **Brings wifi back.** For phones that lose it while they sleep. Off until you grant it.
- **Reaches other networks.** The full build goes through an SSH relay of yours: no VPN, no open router port.

## Pick your build

| | [`adb-lazarus-core.apk`](https://github.com/nebulosa/android-adb-lazarus/releases/latest) | [`adb-lazarus-full.apk`](https://github.com/nebulosa/android-adb-lazarus/releases/latest) |
|---|---|---|
| **For** | A device on your own network | A phone somewhere else |
| **Network** | Has no permission to use it | Only once you switch remote access on |
| **Size** | 45 KB | 146 KB |

If the phone is within reach of your wifi, take core. Either installs over the other and keeps its settings.

<details><summary>See their screens</summary><br>
<img src="docs/core.png" width="45%" alt="The core build: the log of what the last checks found and did">
<img src="docs/full.png" width="45%" alt="The full build: remote access is on and a computer is connected">
</details>

## Install

You need Android 14 or newer, and a phone already paired with your computer. Then, only once:

```sh
adb install adb-lazarus-core.apk
adb shell pm grant io.nebulosa.adblazarus android.permission.WRITE_SECURE_SETTINGS
adb shell pm grant io.nebulosa.adblazarus android.permission.POST_NOTIFICATIONS
adb shell dumpsys deviceidle whitelist +io.nebulosa.adblazarus
adb shell cmd appops set io.nebulosa.adblazarus AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore
adb shell cmd appops set io.nebulosa.adblazarus SYSTEM_ALERT_WINDOW allow
```

Only if the phone loses its wifi while it sleeps ([what each one is for](docs/how-it-works.md#wifi-lost-while-asleep)):

```sh
adb shell pm grant io.nebulosa.adblazarus android.permission.ACCESS_FINE_LOCATION
adb shell pm grant io.nebulosa.adblazarus android.permission.ACCESS_BACKGROUND_LOCATION
adb shell cmd appops set io.nebulosa.adblazarus TURN_SCREEN_ON allow
```

**Then open the app once.** Until you do, Android does not start it at boot.

## First use

On your computer (Linux or WSL2), clone this repo, connect by hand once, and leave the watcher running:

```sh
adb connect <ip>:<port>
watcher/adb-lazarus-watch.sh
```

To run it from cron, see the [setup guide](docs/setup.md#on-the-computer).

## Remote access

Phone in another house? Take the full build, a machine of yours that is always on, and [this guide](docs/remote-access.md).

## Good to know

- **Security:** wireless debugging and port 5555 stay open to your network. adb still asks for a paired key.
  Use it on a development phone, on a network you trust. [More](docs/security-and-limits.md).
- Remote access needs wifi on the phone. Over mobile data it has not been seen working.
- It has been tested on few vendors. Others may need [their own battery exemption](docs/setup.md#on-the-phone).
- Nothing brings back a phone that is off, or an app stopped with "Force stop".

## Build

No Gradle, only Docker. The [build guide](docs/build.md) covers both builds, signing and the tests.

## License

[WTFPL](LICENSE), version 2. The full build also carries [JSch](https://github.com/mwiede/jsch), under its own licenses.
