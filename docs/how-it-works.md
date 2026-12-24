# How it works

## The problem

A phone you drive over wireless adb (automation, tests, a device on a shelf) keeps dropping off,
and each time someone has to pick it up:

- Android switches **wireless debugging off** at every reboot and whenever the wifi network
  changes. A reboot switches USB debugging off too on some phones, and with both off the adb
  daemon stops.
- The wireless-debugging **port is random** and changes each time it comes back.
- The phone's **address changes**: Android uses one MAC address per wifi network, the router
  gives each MAC its own lease, so moving between two networks of the same router is enough.

## Two halves

The phone switches debugging back on; the computer finds out where the phone is now.

```
 WHAT BREAKS THE LINK          ┌──────────────────── PHONE ─────────────────────┐
                               │                                                │
 reboot ─────────────────────► │ Android switches off: USB + wireless debugging │
 wifi re-joins ──────────────► │ Android switches off:       wireless debugging │
                               │                                                │
                               │  app "ADB Lazarus": four triggers, one job     │
                               │  ┌─────────────────────────────┐               │
                               │  │ 1 boot                      │─┐             │
                               │  │ 2 exact alarm, every 5 min  │─┤  writes:    │
                               │  │ 3 service: "wifi connected" │─┼► USB  = on  │
                               │  │ 4 system jobs (safety net)  │─┘  wifi = on  │
                               │  └─────────────────────────────┘       │       │
                               │                                        ▼       │
                               │        adb listens on a RANDOM port            │
                               └───────────────────────┬────────────────────────┘
                                                       │  the LAN
                               ┌───────────────────────┴────── COMPUTER ────────┐
                               │ adb-lazarus-watch.sh (one copy, e.g. from cron)│
                               │                                                │
                               │ link up? ── yes ──► nothing to do              │
                               │     │ no                                       │
                               │     ▼                                          │
                               │ 1 last address: last port, then port 5555      │
                               │ 2 one knock on 5555 at every address of the LAN│
                               │ 3 port sweep, only on hosts that may be the    │
                               │   phone (by MAC address)                       │
                               │     │ connected, and the serial number matches │
                               │     ▼                                          │
                               │ opens port 5555 if shut, writes "ip:port" to   │
                               │ the state file ◄── your other tools read it    │
                               └────────────────────────────────────────────────┘
```

**The app** (`app/`) writes two system settings, `adb_enabled` and `adb_wifi_enabled`, back to 1
whenever it finds them off. It has independent triggers because vendor Android builds hold each of
them back in their own way: a boot receiver, an exact alarm every 5 minutes, a foreground service
told by the system when wifi connects or a switch moves (it also looks every 2 minutes), and two persisted jobs. Each one sets up all
the others again, and all of them work after a reboot **before anyone unlocks the phone**.

When Android undoes the switch three times in a row (a wifi access point nobody accepted for
debugging), the app asks again every 10 minutes, not at every trigger, so its dialog is not a siege.
A crash ends the process without Android's crash handling, which would leave the app with no alarms;
the next trigger starts it again, and the crash is on the app's screen and in its status.

**The watcher** (`watcher/`) runs on the computer. When the link is down it looks for the phone,
cheapest attempt first:

1. The last address that worked, on its last port and on the fixed port 5555.
2. One TCP knock on port 5555 at each of the 254 addresses of the LAN (about 3 seconds). It tells
   which hosts are alive and which have 5555 open. `adb tcpip 5555` survives a wifi change, so
   this alone finds a phone that changed address without rebooting.
3. A sweep of ports 30000-49999, for the random wireless-debugging port, only on hosts that may
   be the phone. After connecting it moves to port 5555, and runs `adb tcpip 5555` first
   only when the phone says that port is not open, because that restarts adbd and cuts the link.

How it tells the phone from everything else on the network:

| State file | Holds | Effect |
|---|---|---|
| `serial` | The phone's serial number, recorded at the first link | A host is the phone only if its serial matches |
| `phone-macs` | Every MAC address the phone has had | A host with one of these is tried every round (60 s) |
| `other-macs` | Devices that were alive while the phone was linked at another address | Never tried, even with port 5555 open |
| `address` | The last good `ip:port` | What your other tools read |

The phone may also be linked through a port forward, `adb connect 172.18.0.1:15555` say. The watcher asks the phone
for its own addresses, and when the link's is not one of them it keeps the link as it is: it opens no port through it
and learns nothing about the LAN from it.

A host nobody has identified yet is tried at most every 5 minutes, and every 15 minutes once the
link has been down for an hour. So the port sweeps go to the phone, not to the television.

## Phones that stop apps

Beside Android's own battery exemption, some makers run a manager that stops apps and then refuses to start
them again: MediaTek's DuraSpeed, for one. What it does was read on a phone that has it, and the app answers
each part:

| What the manager does | What the app does |
|---|---|
| Stops idle apps when the screen goes off or memory runs short | Runs a foreground service, which it spares |
| Refuses services, jobs and system broadcasts to an app whose process ended; each service or job it refuses marks the app as stopped, and Android gives a stopped app no boot | Asks for none of them on such a phone. Its own exact alarms are let through, and are addressed to the app even when stopped. Beside the one of every 5 minutes there is a second one half a minute ahead, which the service puts off every 20 s while it lives: ended by a phone short of memory, the app is back in 10 to 30 s with the screen on. That one never wakes a phone, and Android holds such alarms back while the screen is off: there it may take until the other one |
| Might refuse the alarm too | A last-resort alarm opens a screen with nothing on it, over before it could be seen: MediaTek's does not refuse a screen. Every other trigger puts that alarm off, so it only rings after 12 minutes with none of them |
| Has Android keep the app from running in the background, which a reboot does not undo | Sees it and opens that same screen, which is what makes the manager let go |

So nobody has to find the app in that manager's list.

**What `SYSTEM_ALERT_WINDOW` («display over other apps») is for**: the two empty screens of this table, and the
black one of [the wifi](#wifi-lost-while-asleep).
Android lets no app open a screen by itself from the background without it. The app draws over nothing.
**Without it** everything else works the same: the boot, the alarm every 5 minutes, the service. What is lost is
the last resort, on a phone that refused even the alarm, and getting out of that restriction by itself: someone
would have to open the app once. `status` says which it is, `last-resort=yes` or `no`, and `restricted`.

What it cannot survive is «Force stop», by hand or by a manager: Android then takes away its alarms too, until
someone opens it.

## Wifi lost while asleep

With the display off, Android leaves the search for known networks to the wifi chip. On some phones that search
never finds them again, and the wifi is gone until somebody lights the display. Seen on an Honor with Android 16.

With the wifi switched on and not connected, and the display off, the app asks for a scan 10 s after the loss, and for
another 20 s later. A manager that freezes apps, as MagicOS does with one it was not told to leave alone, puts that
off to the app's next alarm: 5 minutes at most. If that does not do, or Android refuses the scan, as it does in deep
Doze, it lights the display, black, for 15 s at most and then until the phone's own screen timeout. A round that fails
puts the next one off, from 4 minutes up to 2 hours, until the wifi is back. It does nothing with the wifi switched
off, during a call, or with the display already on, and a touch while it is lit leaves the phone to whoever touched
it.

What adb granted is what is on. `status` says it in `wifi-back`:

| Granted | What for |
|---|---|
| `ACCESS_FINE_LOCATION` and `ACCESS_BACKGROUND_LOCATION` | The scan. Android asks for them because a scan could tell where the phone is. The app only asks for it: it never reads its results nor a position. The phone's location must be on |
| `TURN_SCREEN_ON` | The display |

A phone that stays awake while charging would never put that display off. So the app writes down
`stay_on_while_plugged_in`, sets it to 0 for as long as the light lasts, and puts the same value back once the display is
off, or at once if somebody touches it. Killed in between, or restarted, it does so when it next starts; a value
somebody else set meanwhile stays. `status` says `display-stays-on`, and the display is not lit, where that cannot be
done: without `SYSTEM_ALERT_WINDOW`, which is how a touch is noticed, or with a screen timeout over 10 minutes.

To switch it off:

```sh
adb shell pm revoke io.nebulosa.adblazarus android.permission.ACCESS_BACKGROUND_LOCATION
adb shell pm revoke io.nebulosa.adblazarus android.permission.ACCESS_FINE_LOCATION
adb shell cmd appops set io.nebulosa.adblazarus TURN_SCREEN_ON default
```

## Measured

On one phone (Honor JDY-LX3, Android 16, MagicOS 10), with the watcher on WSL2 and adb in a Docker container.

| Situation | Result |
|---|---|
| Reboot | The app wrote both switches 3 min 28 s after the reboot command, as soon as the phone was up |
| Wifi cut while asleep, the app frozen by MagicOS | Back 2 s after the app's scan, twice of two: 2 min 13 s and 2 min 58 s after the cut |
| Same, in forced deep Doze | Scan refused, back 2 s after the display was lit; off again after the phone's 60 s |
| Same, with location not granted | Back 2 s after the display was lit |
| Phone at an address the watcher did not know, port 5555 open | Link back in 17 s |
| Same, and port 5555 unusable (the state after a reboot) | Recognised by its MAC, swept, link back in 11 s |
