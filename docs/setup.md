# Set up

## Requirements

- **Phone:** Android 14 or newer, developer options on, wireless debugging paired once with the computer, and
  the wifi network accepted for wireless debugging once ("Always allow on this network").
- **Computer:** Linux or WSL2, on the same /24 network as the phone, with `bash`, `python3`, `timeout` and `adb`
  (or any command that runs it, such as `docker exec my-adb adb`).

## On the phone

Install the app and give it its permissions with the commands in the [README](../README.md#install).
`AUTO_REVOKE_…` keeps Android from putting it to sleep as an app nobody opens. `SYSTEM_ALERT_WINDOW` is for the
[last resort](how-it-works.md#phones-that-stop-apps).

Then, on the phone:

- **Open the app once.** Android delivers no boot broadcast to an app that was never opened. Its screen shows
  the last check and a short log.
- **Exempt it from the vendor's battery manager, if it has one.** The app is made to come back without that, and
  it costs nothing. On Honor and Huawei: Settings → Apps → App launch → ADB Lazarus → manage manually, and allow
  auto-launch, secondary launch and run in background. Other vendors have their own screen for this.
- **Leave its notification alone.** It belongs to the foreground service. Force-stopping the app cancels its
  alarms until you open it again.

To see how it is, from adb:

```sh
adb shell am broadcast -n io.nebulosa.adblazarus/.ShellReceiver --es do status
```

To update, or to change from one build to the other, use `adb install -r`. The permission and the settings stay.
Core over full closes the tunnel and leaves its settings where they were, unused. Full over core brings it back.

## On the computer

Connect to the phone once by hand (`adb connect <ip>:<port>`), then start the watcher. The first
device it links to is recorded as the phone. From cron, one copy at a time:

```cron
*/5 * * * * flock -n $HOME/.adb-lazarus.lock $HOME/android-adb-lazarus/watcher/adb-lazarus-watch.sh >> $HOME/.adb-lazarus.log 2>&1
```

It runs until killed; cron and `flock` only start it again if it ever dies.

| Variable | Default | Meaning |
|---|---|---|
| `LAZARUS_DIR` | `~/.cache/adb-lazarus` (under `$XDG_CACHE_HOME` when set) | Folder of the state files |
| `LAZARUS_ADB` | `adb` | The adb command, arguments allowed: `"docker exec my-adb adb"` |
| `LAZARUS_NO_FIXED` | unset | `1` skips every attempt on port 5555, to test the sweep path |

Addresses given as arguments add their /24 to the search, beside the computer's own network.

Your scripts then take the address from the state file:

```sh
adb -s "$(cat ~/.cache/adb-lazarus/address)" shell getprop ro.product.model
```

The state is a cache: delete the folder and the watcher learns it again at the next link, taking the first
device that answers adb as its phone. That is also how you make it watch a different phone.
