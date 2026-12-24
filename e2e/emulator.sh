#!/usr/bin/env bash
# The full build on a real Android 15 with a PIN: set up by its screen, paired and driven through a throwaway
# relay by the real script, then broken in every way that a script can break it. Android's own adbd, mDNS and key
# store are the ones at work. Needs docker, /dev/kvm and about 6 GB of memory: run it on a build machine, with
# both APKs in app/build/ and the numbered ones of `update` in app/build/next/ (e2e/next.sh makes them). From the
# repo:
#   bash e2e/emulator.sh [PART…]     results (screens, logs) in out/
# Parts, in this order when none is named:
#   first     nothing leaves the phone before it is asked to; first time, by hand, with mDNS blocked
#   recover   each way of losing it, and how long it takes to be back
#   vendor    a phone whose maker refuses every ordinary start
#   doze      forced Doze, with the relay cut under it (SOAK minutes, default 40)
#   asleep    the relay cut under a phone that is suspended whenever the app lets it
#   wifi      the network gone while the display is off: the scans, the display, and when to keep still
#   update    in place through its own tunnel, one build over the other, and the way back from a bad one
set -euo pipefail
cd "$(dirname "$0")/.."
if [ "${1:-}" != inside ]; then
  mkdir -p out
  docker build -q --target emulator -t lazarus-emulator - < e2e/Dockerfile >/dev/null
  exec docker run --rm --device /dev/kvm --cap-add NET_ADMIN -e SOAK \
    -v "$PWD:/repo:ro" -v "$PWD/out:/out" \
    lazarus-emulator bash /repo/e2e/emulator.sh inside "$@"
fi
shift
parts=("$@"); [ ${#parts[@]} -gt 0 ] || parts=(first recover vendor doze asleep wifi update)

start=$(date +%s) n=0 failed=0
export LAZARUS_REMOTE_DIR=/root/p LAZARUS_TIMEOUT=20
PKG=io.nebulosa.adblazarus
E=emulator-5554 PIN=1234
hand() { timeout 180 adb -s $E "$@"; }           # the emulator's own console link: what a person's hand does. It hangs at times
ui() { python3 -I /repo/e2e/ui.py $E "$@"; }
remote() { /repo/remote/adb-lazarus-remote.sh "$@"; } # what the owner does, from far away
snap() { hand exec-out screencap -p > "/out/$1.png"; }
ok() {
  local name=$1 t=$SECONDS; shift; n=$((n + 1))
  if "$@" > /tmp/out 2>&1; then echo "ok   $name ($((SECONDS - t)) s)"
  else echo "FAIL $name ($((SECONDS - t)) s)"; tail -n 40 /tmp/out | sed 's/^/     /'; failed=$((failed + 1)); snap "fail-$n" || true; fi
}
within() { local end=$((SECONDS + $1)); shift; until "$@" >/dev/null 2>&1; do [ $SECONDS -lt $end ] || { "$@"; return 1; }; sleep 1; done; }
not() { ! "$@"; }
listening() { [ -n "$(ss -Hltn 'sport = :4040')" ]; }
closed() { ! listening; }
answers() { [ "$(remote adb shell getprop ro.product.model | tr -d '\r')" = "$MODEL" ]; }
# A port still open may be the session from before: what counts is one made since `mark`.
sessions() { grep -c 'Accepted publickey for adbrelay' /var/log/sshd.log || true; }
mark() { was=$(sessions); }
fresh() { [ "$(sessions)" -gt "$was" ] && listening; }
back() { fresh && answers; }
root() { hand root >/dev/null 2>&1 || true; sleep 4; hand wait-for-device; }
setting() { hand shell settings get global "$1" | tr -d '\r'; }
is() { [ "$(setting "$1")" = "$2" ]; }
locked() { hand shell dumpsys trust | grep 'deviceLocked=1' >/dev/null; }
unlock() { # a PIN typed at an open phone would go to whatever is on its screen
  awake; if locked; then hand shell input text $PIN; hand shell input keyevent ENTER; sleep 3; fi
}
booted() { [ "$(hand shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; }
restart() { mark; hand reboot; sleep 20; within 300 booted; }
relay() { /usr/sbin/sshd -E /var/log/sshd.log; }
cut_relay() { pkill -KILL -u adbrelay || true; } # there may be no session to cut
# What the app itself says, asked by the hand: it answers with the tunnel down.
said() { hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do status" | grep -oE "$1"; }
remote_says() { remote diagnose | head -n1 | grep -E "$1"; }
finish() { timeout 60 adb -s $E logcat -d > /out/logcat.txt 2>&1 || true; cp /var/log/sshd.log /out/ || true; timeout 20 adb -s $E emu kill >/dev/null 2>&1 || true; }

boot_phone() {
  "$ANDROID_HOME/emulator/emulator" -avd phone -no-window -no-audio -no-boot-anim -no-snapshot -gpu swiftshader_indirect \
    -accel on -memory 3072 > /out/emulator.log 2>&1 &
  trap finish EXIT
  within 600 booted; sleep 10
}

awake() { hand shell "svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard"; sleep 2; }

calm() { ! ui see "isn't responding" 1 || { ui tap '^Wait$' 5; sleep 20; false; }; } # a slow emulator's System UI

make_relay() { # this container, which the emulator reaches at 10.0.2.2: relay and computer are one machine here
  ssh-keygen -q -A
  cp /repo/remote/sshd-relay.conf /etc/ssh/sshd_config.d/20-adbrelay.conf
  relay
  mkdir -p /root/.ssh /root/p; chmod 700 /root/.ssh
  ssh-keygen -q -t ed25519 -N '' -f /root/.ssh/id_ed25519
  install -d -m 700 -o driver /home/driver/.ssh; cp /root/.ssh/id_ed25519.pub /home/driver/.ssh/authorized_keys
  ip addr add 10.0.2.2/32 dev lo # the same name for the relay from both sides
  sed 's/^/10.0.2.2 /' /etc/ssh/ssh_host_ecdsa_key.pub > /root/.ssh/known_hosts
  printf 'RELAY=driver@10.0.2.2\nLISTEN=4040\nLOCAL_PORT=4140\n' > /root/p/config
}

mdns() { # mdns off|on: what a phone whose mDNS answers nothing looks like. A reboot undoes it
  local t c=-I; [ "$1" = off ] || c=-D
  for t in iptables ip6tables; do hand shell "$t $c OUTPUT -p udp --dport 5353 -j DROP; $t $c INPUT -p udp --dport 5353 -j DROP"; done
}

debugging_page() {
  local i
  hand shell settings put global development_settings_enabled 1 # the seven taps on the build number
  for i in 1 2 3 4; do
    hand shell am force-stop com.android.settings
    hand shell am start -W -a android.settings.APPLICATION_DEVELOPMENT_SETTINGS >/dev/null
    ui scroll-to '^Wireless debugging$' 60 >/dev/null; hand shell input swipe 500 1500 500 1100 300; sleep 2
    ui tap '^Wireless debugging$' >/dev/null
    if ui see '^Use wireless debugging$' 8 >/dev/null 2>&1; then return 0; fi
  done
  echo "the wireless debugging page did not open"; return 1
}

pair_by_hand() {
  debugging_page || return 1
  if ! is adb_wifi_enabled 1; then
    ui tap '^Use wireless debugging$'
    if ui tap '^Always allow on this network$' 8; then ui tap '^(Allow|ALLOW)$'; fi
  fi
  ui tap 'Pair device with pairing code' || return 1
  remote pair "$(ui see '^[0-9]{6}$')" || return 1
  sleep 2; hand shell input keyevent KEYCODE_BACK; hand shell input keyevent KEYCODE_HOME
}

# How many packets this app sent since `count_from_now`, loopback included.
count_from_now() {
  local t uid; root
  uid=$(hand shell "dumpsys package $PKG" | grep -m1 -oE '(appId|userId)=[0-9]+' | grep -oE '[0-9]+')
  for t in iptables ip6tables; do
    hand shell "while $t -D OUTPUT -m owner --uid-owner $uid -j ACCEPT 2>/dev/null; do :; done; $t -I OUTPUT 1 -m owner --uid-owner $uid -j ACCEPT"
  done
}
no_packet() {
  local s; s=$(for t in iptables ip6tables; do hand shell "$t -nvxL OUTPUT 1"; done | awk '{s += $1} END {print s + 0}')
  echo "$s packets"; [ "$s" = 0 ]
}
wake_all() { for _ in 1 2 3; do hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do check" >/dev/null; sleep 15; done; }

part_first() {
  hand install -r /repo/app/build/adb-lazarus-full.apk >/dev/null
  hand shell am start -W -n $PKG/.MainActivity >/dev/null
  ok "it runs" within 30 ui see 'Last check'
  hand shell pm grant $PKG android.permission.WRITE_SECURE_SETTINGS
  count_from_now; wake_all; sleep 130 # past a tick of the service
  ok "never configured, it sends not one packet" no_packet
  hand shell pm revoke $PKG android.permission.WRITE_SECURE_SETTINGS
  mdns off
  awake
  hand shell "am start -W -a android.intent.action.VIEW -d '$(remote link adbrelay)'" >/dev/null
  ok "a link asks before it is used" ui see 'adbrelay@10.0.2.2:22'
  hand shell settings put system accelerometer_rotation 0; hand shell settings put system user_rotation 1; sleep 4
  ok "and still asks after the screen turned" ui see 'adbrelay@10.0.2.2:22'
  hand shell settings put system user_rotation 0; sleep 4
  ok "the settings are accepted" ui tap '^(Use it|USE IT)$'
  ok "remote access starts off" ui see 'State: off'
  count_from_now; wake_all
  ok "configured and off, it sends not one packet" no_packet
  ui tap "Send this phone's key" >/dev/null
  ok "the phone's key can be sent" ui see 'ecdsa-sha2-nistp256 [A-Za-z0-9+/=]+ adb-lazarus'
  hand shell input keyevent KEYCODE_BACK
  hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do key" \
    | grep -oE 'ecdsa-sha2-nistp256 [A-Za-z0-9+/=]+ adb-lazarus' | remote keyline > /etc/ssh/adbrelay.keys
  guarded() {
    "$(find "$ANDROID_HOME/build-tools" -name aapt2 | tail -n1)" dump xmltree --file AndroidManifest.xml \
      /repo/app/build/adb-lazarus-full.apk | grep -A8 'ShellReceiver' | grep 'permission.*DUMP'
  }
  ok "only a sender with DUMP, which is adb's shell, gives it orders" guarded
  ok "switched on" ui tap '^Remote access$'
  ui tap '^(Allow|ALLOW)$' 5 >/dev/null || echo "     (no question about notifications)"
  ok "the phone holds its port on the relay" within 30 listening
  ok "the screen says so" ui see 'State: on, waiting for a computer'; snap 1-on
  ok "paired through the relay, with no mDNS" pair_by_hand
  ok "driven through the relay" within 60 answers
  ok "the permission and exemptions are given through the relay" remote setup
  ok "and all are there" said 'may-switch=yes no-battery-limits=yes exact-alarms=yes restricted=no last-resort=yes never-unused=yes'
  ok "the pairing no longer expires" within 20 is adb_allowed_connection_time 0
  diagnosis() { remote diagnose > /out/diagnosis.txt; grep -E '=ADB' /out/diagnosis.txt; }
  ok "a diagnosis can be asked for" diagnosis
  trusted() { hand shell cat /data/misc/adb/adb_temp_keys.xml | tr -c '[:print:]\n' '.' | grep -oE '([0-9a-f]{2}:){5}[0-9a-f]{2}'; }
  ok "the wifi's access points are accepted from far away" remote trust-wifi; trusted | sort -u | sed 's/^/     /'
  mdns on
  hand shell locksettings set-pin $PIN >/dev/null
}

part_recover() {
  hand shell settings put global adb_wifi_enabled 0; sleep 1
  ok "wireless debugging switched off" within 60 answers
  hand shell settings put global adb_enabled 0; sleep 1
  ok "USB debugging switched off" within 30 is adb_enabled 1
  hand shell svc wifi disable; sleep 25
  route=$(hand shell ip route get 10.0.2.2 2>&1) || true # with no route it fails, and would fail a pipe it is in
  if grep -q unreachable <<<"$route"; then
    echo "     (this emulator has no mobile network: the tunnel over mobile data is not tested)"
  else # the relay may hold the port for the old session up to 80 s
    ok "with no wifi the app answers over the mobile network, and says so" within 200 remote_says 'wifi=(off|none)'
  fi
  hand shell svc wifi enable
  ok "wifi off and on" within 120 answers
  mark; hand shell cmd connectivity airplane-mode enable; sleep 20; hand shell cmd connectivity airplane-mode disable
  ok "airplane mode on and off" within 180 back
  root
  mark; hand shell "kill -9 \$(pidof $PKG)"; ok "its process killed" within 400 back
  mark; hand shell am crash $PKG; sleep 10; hand shell am crash $PKG
  ok "two crashes within a minute" within 400 back
  ok "the crash is written down" said 'crash=[0-9][^ ]*'
  mark; for _ in 1 2 3 4; do hand shell am crash $PKG; sleep 4; done
  resting() { hand logcat -d -s AdbLazarus:W | grep 'resting after three crashes'; }
  ok "crashing without end, it rests" within 300 resting
  ok "and tries again at the next alarm" within 400 back
  mark; hand shell cmd activity stop-app $PKG; ok "stopped from the list of active apps" within 700 back
  mark; pkill -x sshd || true; cut_relay; sleep 12
  ok "a lost session keeps it awake for the first retries" stays_awake; sleep 48
  relay; ok "the relay down for a minute" within 120 back; ok "and then it may sleep" within 5 not stays_awake
  sleep 65; pkill -x sshd || true; cut_relay; sleep 100 # past the minute that earns it again
  ok "the relay down for longer, it is not kept awake" not stays_awake
  hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do check" >/dev/null; sleep 5 # as the alarm does
  ok "nor again at the next alarm" not stays_awake
  mark; relay; ok "and it comes back all the same" within 330 back
  mark; pkill -STOP -u adbrelay; ok "a dead relay session that holds the port is found out" within 330 replaced
  cut_relay; ok "and the port is taken when it is free" within 120 back # the relay's own ClientAlive does it in 80 s
  restart
  ok "restarted and NOT unlocked" within 240 back
  ok "and it is locked since the boot" remote_says 'unlocked=no'
  unlock; ok "then unlocked, nothing breaks" within 60 answers
  ok "and it knows" within 60 remote_says 'unlocked=yes'
  root; hand shell "dd if=/dev/zero of=/data/local/tmp/full bs=1048576 2>/dev/null; dd if=/dev/zero of=/data/local/tmp/full2 bs=1 2>/dev/null & sleep 5; kill \$! 2>/dev/null; df /data | tail -n1" | sed 's/^/     /' || true
  restart; ok "restarted with its storage full, NOT unlocked" within 300 back
  root; hand shell rm -f /data/local/tmp/full /data/local/tmp/full2; unlock
  hand shell settings put global auto_time 0; hand shell "date $(date -d '+9 days' +%m%d%H%M%Y.%S)" >/dev/null
  restart; ok "nine days later by its clock, the pairing holds" within 300 back
  root; hand shell "date $(date +%m%d%H%M%Y.%S)" >/dev/null; unlock
}
stays_awake() { hand shell dumpsys power | grep "PARTIAL_WAKE_LOCK.*AdbLazarus:recovering"; }
replaced() { [ "$(sessions)" -gt "$was" ]; }

# What a vendor's manager does to an app that is not on its list, played by hand. MediaTek's, the one this was
# written against, refuses services, jobs and system broadcasts to an app whose process ended, and has Android
# keep it from running in the background until one of its screens opens.
# What only the system may do: 93 is IPackageManager.setPackageStoppedState in this very image (Android 15).
stop_mark() { hand shell service call package 93 s16 $PKG i32 1 i32 0; }

# An empty app by the name of MediaTek's manager: its being there is what the app looks at.
fake_manager() {
  local bt; bt=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n1); mkdir -p /tmp/manager; cd /tmp/manager
  echo '<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="com.mediatek.duraspeed">
    <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="35" /><application android:hasCode="false" /></manifest>' > AndroidManifest.xml
  "$bt/aapt2" link --manifest AndroidManifest.xml -I "$(ls -d "$ANDROID_HOME"/platforms/android-*/android.jar | sort -V | tail -n1)" -o m.apk
  keytool -genkeypair -keystore k.p12 -storepass changeit -alias k -keyalg RSA -dname CN=e2e 2>/dev/null
  "$bt/apksigner" sign --ks k.p12 --ks-pass pass:changeit m.apk; cd - >/dev/null
  hand install /tmp/manager/m.apk >/dev/null
}
soon_set() { hand shell dumpsys alarm | grep "ELAPSED #.*$PKG}"; } # the kind that does not wake the phone

part_vendor() {
  local c
  root
  alive() { [ -n "$(hand shell pidof $PKG)" ]; }
  ok "where Android restarts the service, no second alarm" not soon_set
  fake_manager; hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do check" >/dev/null # as the alarm does
  ok "with the maker's manager there is one" within 20 soon_set
  hand shell "kill -9 \$(pidof $PKG)"; stop_mark; sleep 3
  ok "its process killed: Android does not restart it" not alive
  ok "and marked as stopped, it is back in seconds" within 40 alive
  hand uninstall com.mediatek.duraspeed >/dev/null; sleep 3
  hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do check" >/dev/null
  jobs_set() { [ "$(hand shell "dumpsys jobscheduler $PKG | sed '/Job history/q'" | grep -c 'JOB #.*KeepJob')" -ge 2 ]; }
  ok "without the manager it takes that alarm away" within 30 not soon_set
  ok "and has its jobs again" within 30 jobs_set # what follows disables them, as they are
  for c in BootReceiver KeepJob KeepService; do hand shell pm disable $PKG/io.nebulosa.adblazarus.$c >/dev/null; done
  hand shell "kill -9 \$(pidof $PKG)" || true; sleep 3; stop_mark; sleep 2
  stopped() { hand shell dumpsys package $PKG | grep 'stopped=true' >/dev/null; }
  ok "services and jobs refused, its process killed, and marked as stopped" stopped
  ok "its own alarm still starts it" within 340 alive
  for c in AlarmReceiver BootReceiver KeepJob KeepService; do hand shell pm disable $PKG/io.nebulosa.adblazarus.$c >/dev/null; done
  hand shell input keyevent KEYCODE_HOME; hand shell input keyevent KEYCODE_SLEEP; sleep 2
  hand shell "kill -9 \$(pidof $PKG)" || true; sleep 5 # disabling its service may have ended it already
  ok "receivers, services and jobs refused, its process killed: gone" not alive
  ok "the last-resort alarm starts it, asleep and locked" within 760 alive
  for c in AlarmReceiver BootReceiver KeepJob KeepService; do hand shell pm enable $PKG/io.nebulosa.adblazarus.$c >/dev/null; done
  mark; hand shell am start -n $PKG/io.nebulosa.adblazarus.MainActivity >/dev/null; ok "let go, it is whole again" within 120 answers
  hand shell input keyevent KEYCODE_HOME; hand logcat -c
  hand shell cmd appops set $PKG RUN_ANY_IN_BACKGROUND ignore
  ok "restricted by Android, it says so" within 30 said 'restricted=yes'
  opened() { hand logcat -d -s AdbLazarus:I | grep 'last-resort'; }
  ok "and opens a screen to be let out" within 400 opened
  restart; ok "restarted while restricted, NOT unlocked" within 900 back
  hand shell cmd appops set $PKG RUN_ANY_IN_BACKGROUND allow; unlock
}

part_doze() {
  local minutes=${SOAK:-40} cuts=0 lost=0 worst=0 end t
  hand shell svc power stayon false; hand shell input keyevent KEYCODE_SLEEP; hand shell dumpsys battery unplug >/dev/null; hand shell cmd power set-mode 1 >/dev/null
  hand shell dumpsys deviceidle force-idle deep >/dev/null; echo "     doze $(hand shell dumpsys deviceidle get deep), battery saver $(setting low_power)"
  end=$((SECONDS + minutes * 60))
  while [ $SECONDS -lt $end ]; do
    mark; cut_relay; cuts=$((cuts + 1)); t=$SECONDS
    within 700 fresh >/dev/null || lost=$((lost + 1))
    [ $((SECONDS - t)) -le $worst ] || worst=$((SECONDS - t))
    hand shell dumpsys deviceidle force-idle deep >/dev/null; sleep 240
  done
  echo "     $cuts cuts in $minutes min of forced Doze, slowest return $worst s"
  ok "every cut under Doze is mended" [ $lost = 0 ]
  dozing() { [ "$(hand shell dumpsys deviceidle get deep | tr -d '\r')" = IDLE ]; }
  ok "still dozing at the end" dozing
  hand shell dumpsys power | grep 'PARTIAL_WAKE_LOCK.*AdbLazarus' | sed 's/^/     wake lock held: /' || echo "     no wake lock held"
  hand shell dumpsys batterystats $PKG | grep -E 'Wake lock AdbLazarus|Foreground services|Wakeup alarm' | sed 's/^/     /' || true
  ok "adb goes in, dozing" within 120 answers
  hand shell dumpsys deviceidle unforce >/dev/null; hand shell dumpsys battery reset; hand shell cmd power set-mode 0 >/dev/null; unlock
}

# Forced Doze suspends nothing, and this emulator, once suspended for real, is woken by no alarm. So the kernel's part is
# played here: when Android says that the app holds no wake lock the whole machine is stopped, timers and all, and it
# goes on at the next alarm, five minutes after the one before, whose check is asked for in its place.
part_asleep() {
  local t alarm=300 stopped=0 since
  machine() { hand emu avd "$1" >/dev/null; }
  holds() { hand shell dumpsys power | grep "PARTIAL_WAKE_LOCK.*AdbLazarus"; }
  hand shell input keyevent KEYCODE_SLEEP; sleep 65 # a session that held for a minute
  ok "with nothing to do it holds no lock" not holds
  mark; pkill -x sshd || true; cut_relay; t=$SECONDS
  while ! fresh && [ $((SECONDS - t)) -lt 400 ]; do
    [ $((SECONDS - t)) -lt 20 ] || pgrep -x sshd >/dev/null || relay
    if holds >/dev/null; then sleep 1; continue; fi
    machine stop; since=$SECONDS
    while [ $((SECONDS - t)) -lt $alarm ]; do sleep 1; pgrep -x sshd >/dev/null || [ $((SECONDS - t)) -lt 20 ] || relay; done
    machine start; stopped=$((stopped + SECONDS - since)); alarm=$((alarm + 300))
    hand shell "am broadcast -n $PKG/io.nebulosa.adblazarus.ShellReceiver --es do check" >/dev/null
  done
  t=$((SECONDS - t)); echo "     the relay was gone for 20 s; the phone was back after $t s, suspended for $stopped of them"
  ok "a session lost while it slept comes back without waiting for the alarm" [ $t -lt 100 ]
  ok "and adb with it" within 120 answers; unlock
}

part_wifi() {
  local R=$PKG/io.nebulosa.adblazarus.ShellReceiver stay timeout
  wsaid() { timeout 10 adb -s $E logcat -d -s AdbLazarus:I | grep -E "wifi: .*$1"; }
  on_wifi() { hand shell cmd wifi status | grep '^Wifi is connected to' >/dev/null; }
  bright() { hand shell dumpsys power | grep 'mWakefulness=Awake' >/dev/null; }
  lose() { # the network is not there any more, and the display is off
    hand shell input keyevent KEYCODE_SLEEP; sleep 3; hand logcat -c
    hand shell 'for i in $(cmd wifi list-networks | grep -oE "^[0-9]+"); do cmd wifi forget-network $i; done' >/dev/null
  }
  home() { hand shell cmd wifi add-network AndroidWifi open >/dev/null; within "${1:-60}" on_wifi; }
  again() { on_wifi || { awake; hand shell cmd wifi connect-network AndroidWifi open >/dev/null; within 60 on_wifi; }; sleep 5; }
  grant() { hand shell "pm $1 $PKG android.permission.ACCESS_FINE_LOCATION; pm $1 $PKG android.permission.ACCESS_BACKGROUND_LOCATION"; }
  gives_back() { is stay_on_while_plugged_in "$stay"; }
  lights() { again; lose; within 80 wsaid 'lighting the display' >/dev/null; sleep 3; bright && is stay_on_while_plugged_in 0; }
  hand shell cmd location set-location-enabled true; hand shell svc power stayon true; stay=$(setting stay_on_while_plugged_in)
  timeout=$(hand shell settings get system screen_off_timeout | tr -d '\r'); hand shell settings put system screen_off_timeout 30000
  echo "     stay_on_while_plugged_in is $stay"
  ok "off until adb grants it" said 'wifi-back=off'
  lose; sleep 45; ok "and then it does nothing" not wsaid ''; again
  grant grant; ok "the scan alone" said 'wifi-back=scan '
  lose; ok "it asks for a scan in the background" within 30 wsaid 'asked for a scan'
  ok "the wifi comes back" home; ok "and it says how" within 25 wsaid 'back after a scan'
  hand shell cmd appops set $PKG TURN_SCREEN_ON allow
  hand shell cmd appops set $PKG SYSTEM_ALERT_WINDOW deny
  ok "a display that would stay on is not lit" said 'wifi-back=scan,display-stays-on'
  hand shell cmd appops set $PKG SYSTEM_ALERT_WINDOW allow; ok "unless a touch can be told" said 'wifi-back=scan,display '
  ok "two scans, then the display, with that setting at 0" lights
  ok "it goes off by itself while charging" within 45 not bright; ok "and the setting is back" within 5 gives_back
  sleep 15; ok "it is off for good" not bright
  ok "again, on" lights; hand shell input tap 300 300
  ok "a touch gives the setting back at once" within 3 gives_back
  ok "and says so" wsaid 'somebody has the phone'; sleep 35; ok "and keeps the display" bright
  ok "again, on" lights; hand shell "kill -9 \$(pidof $PKG)"
  ok "killed in the middle, the display goes off all the same" within 45 not bright; ok "and the setting is back" within 340 gives_back
  sleep 5; ok "still off" not bright
  ok "again, on" lights; hand install -r /repo/app/build/adb-lazarus-full.apk >/dev/null
  ok "updated in the middle, off" within 45 not bright; ok "and the setting is back" within 340 gives_back
  ok "again, on" lights; hand reboot; sleep 20; within 300 booted
  ok "restarted in the middle, the setting is back" within 340 gives_back; unlock; awake; within 180 calm
  ok "a display that never goes off is not lit" said 'wifi-back=scan,display-stays-on' # this emulator has it so at every boot
  hand shell settings put system screen_off_timeout 30000
  again; hand shell input keyevent KEYCODE_SLEEP; hand shell dumpsys battery unplug; hand shell dumpsys deviceidle force-idle deep >/dev/null
  lose; ok "in deep Doze the scan is refused" within 40 wsaid 'a scan was refused'; ok "and the display is lit at once" within 5 wsaid 'lighting'
  sleep 3; ok "it is on" bright; ok "it goes off" within 60 not bright; ok "and the setting is back" within 5 gives_back
  hand shell dumpsys deviceidle unforce >/dev/null; hand shell dumpsys battery reset
  again; hand shell input keyevent KEYCODE_SLEEP; sleep 2; hand logcat -c; hand shell svc wifi disable
  sleep 45; hand shell "am broadcast -n $R --es do check" >/dev/null; sleep 3
  ok "switched off on purpose, it stays off" not wsaid ''; hand shell svc wifi enable
  grant revoke; hand shell cmd appops set $PKG TURN_SCREEN_ON default; hand shell settings put system screen_off_timeout "$timeout"
  ok "and all of it can be taken away" within 10 said 'wifi-back=off'
  again; unlock; ok "adb comes back" within 120 answers
}

part_update() {
  # The same code numbered higher, both builds. A bad update is played by core, which has no tunnel.
  local N=/repo/app/build/next
  ok "updated through its own tunnel" remote update $N/full-2.apk
  ok "with what it had" said 'may-switch=yes no-battery-limits=yes exact-alarms=yes restricted=no last-resort=yes never-unused=yes'
  bad() { BACK_AFTER=60 remote update $N/core-3.apk $N/full-4.apk; }
  runs_build() { hand shell dumpsys package $PKG | grep -m1 "versionCode=$1 "; }
  ok "an update that never calls home is said" not bad
  ok "and the phone alone puts the other in" within 300 answers
  ok "which is what runs" runs_build 4
  hand install -r $N/core-5.apk >/dev/null
  ok "core over full: the relay's port closes" within 100 closed
  ok "it says what it is" within 60 said 'build=core'
  internet() { hand shell dumpsys package $PKG | grep 'android.permission.INTERNET' >/dev/null; }
  ok "it has no network permission" not internet
  hand shell settings put global adb_wifi_enabled 0; sleep 1
  ok "it keeps wireless debugging on" within 60 is adb_wifi_enabled 1
  mark; hand install -r $N/full-6.apk >/dev/null
  ok "full over core: remote access is as it was left" within 120 back
}

part_off() {
  tap_off() { ui tap '^(Turn off remote access|TURN OFF REMOTE ACCESS)$' && ui see 'someone holding the phone'; }
  awake; within 180 calm; hand shell cmd statusbar expand-notifications; sleep 3
  tap_off_any() { tap_off || { ui tap-last '^Expand$' && tap_off; }; }
  ok "the notification's button asks first" tap_off_any; snap 2-ask
  ok "kept on" ui tap '^(Keep it on|KEEP IT ON)$'; ok "the port is there" listening
  hand shell am start -W -n $PKG/.MainActivity >/dev/null; ui tap '^Remote access$' >/dev/null
  ok "switched off on the screen" ui tap '^(Turn off|TURN OFF)$'
  ok "the relay's port closes at once" within 5 closed
  count_from_now; wake_all; ok "off, it sends not one packet" no_packet
  gone() { { remote check || true; } | grep 'the phone is not'; }
  ok "and this computer says what is missing" gone
}

boot_phone; make_relay
awake; sleep 30; within 300 calm # that dialog comes up to half a minute after the boot, over everything else
MODEL=$(hand shell getprop ro.product.model | tr -d '\r')
echo "     $MODEL, Android $(hand shell getprop ro.build.version.release | tr -d '\r'), up after $SECONDS s"
echo "---- first"; part_first # every other part starts from it
for p in "${parts[@]}"; do [ "$p" = first ] || { echo "---- $p"; "part_$p"; }; done
echo "---- off"; part_off
s=$(($(date +%s) - start))
echo "$n checks on Android, $failed failed, $((s / 60)) min $((s % 60)) s"
[ $failed = 0 ]
