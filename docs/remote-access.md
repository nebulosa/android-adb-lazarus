# Remote access

This needs the **full** build. It is optional, and off until someone switches it on: a phone on **another network** (another house, another
country) driven over adb with no VPN and no port opened on its router. The phone keeps an outgoing SSH
session to a machine you own that is always on, the relay, and your computer reaches adb through it.

```
 PHONE, on any wifi                RELAY, always on              COMPUTER
┌─────────────────────┐        ┌───────────────────────┐      ┌─────────────────────────┐
│ adbd, random port   │        │ sshd                  │      │ adb-lazarus-remote.sh   │
│   ▲ 127.0.0.1       │  ssh   │  account "adbrelay":  │ ssh  │                         │
│   │                 │  -R    │  no shell, one port   │ -L   │                         │
│ app: the tunnel ────┼───────►│  127.0.0.1:4040 ◄─────┼──────┤ 127.0.0.1:4040 ◄── adb  │
└─────────────────────┘        └───────────────────────┘      └─────────────────────────┘
   └──────────────── adb's own pairing and encryption, end to end ─────────────┘
```

- **adbd's port is found on the phone itself**, and followed when it changes: what mDNS says is tried first,
  and on the phones whose mDNS says nothing the app looks at the ports in use. It believes a port only when it
  answers as adbd. The relay's one port serves both of adbd's: a connection that opens with TLS is a pairing,
  one that opens with adb's `CNXN` is a computer connecting.
- **The relay's host key is pinned.** It arrives with the settings; a relay that shows another key is not
  connected to, and nobody is asked.
- **The phone's key is made on the phone**, in Android's key store, which signs with it and never hands it
  out. The screen gives you its public half.
- **It checks itself** at every trigger, and believes no flag: the relay has to answer now, and adbd has to take
  a connection. A session that does not answer is made again; an adbd that stays silent is switched off and on.
- **It comes back by itself**, for ever: 2 s after a failure, doubling up to a minute (each wait a little longer
  or shorter at random), slower when the relay refuses it, up to 5 minutes. A session that is lost keeps the phone
  awake for the first retries, 90 s at most, which covers the up to 80 s that a relay may hold the port for the
  session before; only a session that held for a minute earns that again. After it a sleeping phone wakes for one
  attempt every 5 minutes. A session that dies without a word while the phone sleeps is found out by that same
  alarm. It stays awake while adb moves data and for a minute after, not for as long as a computer is connected.
- **A paired computer stays paired**: while remote access is on, the app keeps Android from forgetting
  computers that have not connected for 7 days (`adb_allowed_connection_time`, the developer option «Disable
  adb authorization timeout»).
- **It is switched off** by the switch on the app's screen or the button in its notification. Both ask first,
  because from far away it cannot be switched on again, and then cut every open connection at once.

## 1. The relay

Any machine with OpenSSH. As root, once:

```sh
useradd --system --no-create-home --home-dir /nonexistent --shell /usr/sbin/nologin adbrelay
cp remote/sshd-relay.conf /etc/ssh/sshd_config.d/20-adbrelay.conf   # keep its Match line: it limits the rest
sshd -t && systemctl reload ssh
```

## 2. The computer

`~/.config/adb-lazarus-remote/config`, where RELAY is your own account there, not the phone's:

```
RELAY=me@relay.example
LISTEN=4040
```

`remote/adb-lazarus-remote.sh link adbrelay` prints the settings to send to the phone. The host key in them
is the one your `known_hosts` already trusts.

When adb runs in a container, `LOCAL_HOST` is the gateway of its docker network and `ADB` the way in:

```
LOCAL_HOST=172.18.0.1
ADB=docker exec -i my-adb adb -P 5038
```

Port 5038 is on purpose: a second adb server, so a command that names no device can never reach this phone
in place of another.

## 3. The phone, the first time

`WRITE_SECURE_SETTINGS` can only be granted over adb, so this first time a person at the phone switches
wireless debugging on, and the tunnel carries the rest:

1. Install the APK and open it.
2. Copy the settings link, tap **Paste settings**, then **Use it**.
3. Tap **Send this phone's key** and send it to you. On your side,
   `adb-lazarus-remote.sh keyline`, with the key on its stdin, prints the line for the relay's
   `/etc/ssh/adbrelay.keys` (owner root, mode 644).
4. Tap the **Remote access** switch, and allow notifications.
5. In Settings, switch on developer options, then **Wireless debugging**; accept the network with "Always
   allow".
6. Tap **Pair device with pairing code** and read you the six digits, leaving them on the screen: leaving
   Settings closes them. On your side: `adb-lazarus-remote.sh pair 123456`. If it does not find the port, the
   dialog shows one under the code: `adb-lazarus-remote.sh pair 123456 41234`.

From then on it is all yours. Once, for the permission and the exemptions (it also switches on Android's own
«Turn on Wi-Fi automatically», so wifi that was switched off by hand comes back when the phone is next near a network
it knows), and to accept every access point of
that wifi (Android trusts access points one by one, and the other band of the same router is another one):

```sh
remote/adb-lazarus-remote.sh setup
remote/adb-lazarus-remote.sh trust-wifi
```

## 4. From day to day

| Command | What it does |
|---|---|
| `check` | The one to run at any time: connects when it is not, and says how the phone is, or what is missing |
| `adb …` | Any adb command, on this phone and on no other |
| `diagnose` | How the phone is and what was tried to find adbd. It works with no adb |
| `app WHAT` | The app's own screen, without the screen: `status`, `check`, `diagnose`, `key`, `use LINK`, `on`, `off` |
| `update APK [BACK]` | Installs over the running app, through the tunnel that this cuts. When the phone does not come back in 10 minutes, it installs BACK by itself. Nothing of this wakes the phone: asleep, it can take much longer than those 10 minutes, with no sure limit, until something else wakes it. BACK is the previous code built again with a higher `versionCode` (`VERSION_CODE=… sh build.sh full`), because Android refuses a lower one |

`use` changes the relay under your own feet: from far away, only with someone at the phone.

## What each key opens

- **The phone's key** (it cannot be copied out, but whoever holds the unlocked phone can use the app): its
  one port on the relay. No shell, no file, no other port, nothing of the relay's network. The worst it does
  is hold that port and answer as if it were the phone, which adb's pairing does not believe.
- **The relay**: whoever has an account on it, or runs a program there, can knock on the phone's adbd and
  see when it is in use. Without a paired adb key they get no further; what passes is encrypted by adb. So
  adbd is as exposed to the relay as it is to the phone's own wifi.
- **Your computer's adb key**: the phone, whole. It is the one to guard.

To revoke a phone: `rm /etc/ssh/adbrelay.keys; pkill -KILL -u adbrelay`.
