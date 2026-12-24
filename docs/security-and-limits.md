# Security and limits

## What you are switching on

This is for a development phone on a network you trust.

- `WRITE_SECURE_SETTINGS` lets an app change protected system settings. This app writes the
  two switches and, with remote access on, the pairing's expiry. While it lights the display it also borrows
  [`stay_on_while_plugged_in`](how-it-works.md#wifi-lost-while-asleep). The permission itself is broad.
- `SYSTEM_ALERT_WINDOW` lets an app draw over others. This one only uses it to open an
  [empty screen](how-it-works.md#phones-that-stop-apps) when all else failed, and works without it.
- `WAKE_LOCK` keeps the phone awake for a few seconds after wifi or a switch changed, so that the switch is written
  back then and not at the next alarm, and in the full build for what remote access needs.
- Location and `TURN_SCREEN_ON` are [optional](how-it-works.md#wifi-lost-while-asleep). The app reads no position and no
  scan.
- Wireless debugging stays on, and port 5555 stays open to the LAN. adb still asks for a paired
  key, so the phone is as safe as the computers holding that key and the network they share.
- While the link is down the watcher sends one connection attempt per address of your LAN per
  minute, and port sweeps to the hosts described above.

What each key of remote access opens is in [remote-access.md](remote-access.md#what-each-key-opens).

## Limits

- The watcher searches the computer's own /24 and the /24 of the phone's last address. A phone on
  another network is reached by [remote access](remote-access.md) alone, and only while it is on wifi:
  Android has no wireless debugging without it.
- Nothing brings back a phone that is off or out of battery, or whose app was stopped with «Force stop». Wifi that was
  switched off by hand stays off, unless Android's own «Turn on Wi-Fi automatically» is on: then Android switches it
  on when the phone is next near a network it knows. The app does not touch that setting;
  [`adb-lazarus-remote.sh setup`](remote-access.md#3-the-phone-the-first-time) switches it on. With the wifi off and mobile data on, the tunnel is meant to stay and `diagnose` to say so; that has
  not been seen working yet. In the one wifi outage of a phone that was watched, 1 h 39 min long, it did not connect
  over mobile data at all, and why is not known. Do not count on it.
- A wifi network that was never accepted for wireless debugging makes Android show its dialog
  once; someone has to tap it, or `trust-wifi` accepts it beforehand from adb (checked on Android 14 and 15).
- Tested on few vendors' phones, and on an Android 15 emulator. Other vendor builds may hold the triggers back differently and need
  their own battery exemptions.
- If the phone's MAC randomisation is set to change on every connection, the watcher cannot know
  it by MAC and falls back to the slower pace for unidentified hosts.
- Under WSL2 the neighbour table and the default route come from Windows (`ARP.EXE`,
  `ROUTE.EXE`). On plain Linux they come from `ip neigh` and `ip route`; that parsing is unit
  tested, but the path has not been run on a real network yet.
