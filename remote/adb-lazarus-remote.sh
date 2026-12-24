#!/usr/bin/env bash
# Drive a phone on another network over adb, through the relay its app keeps a tunnel to.
#
#   phone ──ssh -R──► relay 127.0.0.1:LISTEN ◄──ssh -L── this computer ◄── adb
#
# Usage: adb-lazarus-remote.sh link USER    print the settings link for the phone's app
#        adb-lazarus-remote.sh keyline      read the phone's public key on stdin, print the relay's line for it
#        adb-lazarus-remote.sh pair CODE [PORT]  pair, while the phone shows its pairing code; PORT is the one
#                                           its dialog shows under the code, needed only if it is not found
#        adb-lazarus-remote.sh diagnose     what the app tried to find adbd, and what it saw
#        adb-lazarus-remote.sh up           open the forward and connect adb
#        adb-lazarus-remote.sh check        the one to run at any time: connects when it is not, and says how
#                                           the phone is, or what is missing
#        adb-lazarus-remote.sh setup        give the app its permission and exemptions
#        adb-lazarus-remote.sh app WHAT [ARG]    ask the app: status, check, diagnose, key, use LINK, on, off
#        adb-lazarus-remote.sh trust-wifi   accept, for wireless debugging, every access point in sight that has
#                                           the name of the wifi the phone is on
#        adb-lazarus-remote.sh update APK [BACK]   install over the running app; BACK, an APK with a higher
#                                           version number, goes in by itself if this one never calls home
#        adb-lazarus-remote.sh adb ARGS…    run adb on this phone, and on no other
#        adb-lazarus-remote.sh status       say what is up; exit 0 only when the phone answers
#        adb-lazarus-remote.sh down         disconnect adb and close the forward
#
# LAZARUS_REMOTE_DIR (default ~/.config/adb-lazarus-remote) is one folder per phone. In it, `config`
# holds NAME=value lines:
#   RELAY       the relay as ssh takes it, user@host or a Host of ~/.ssh/config: your own account
#   LISTEN      the relay's loopback port of this phone
#   LOCAL_HOST  the address of this computer the forward listens on (default 127.0.0.1). When adb runs in a
#               container, the gateway address of its docker network.
#   LOCAL_PORT  its port (default LISTEN)
#   ADB         the adb command, arguments allowed (default "adb -P 5038")
#   PACKAGE     the app's package (default io.nebulosa.adblazarus)
# and `serial`, recorded at the first connection: a device with another serial is refused afterwards.
#
# This shares nothing with the LAN watcher. The default adb server is one of its own, on port 5038, so an adb
# command that names no serial can never reach this phone by accident, nor this script the other one.
set -euo pipefail

dir=${LAZARUS_REMOTE_DIR:-${XDG_CONFIG_HOME:-$HOME/.config}/adb-lazarus-remote}
die() { echo "adb-lazarus-remote: $*" >&2; exit 1; }
usage() { sed -n '/^# Usage/,/^#$/s/^# \{0,1\}//p' "${BASH_SOURCE[0]}" >&2; exit 2; }

RELAY="" LISTEN="" LOCAL_HOST=127.0.0.1 LOCAL_PORT="" ADB="adb -P 5038"
PACKAGE=io.nebulosa.adblazarus
read_config() {
  local line name value
  [ -f "$dir/config" ] || die "no $dir/config (the top of this script says what goes in it)"
  while IFS= read -r line || [ -n "$line" ]; do
    [[ $line =~ ^[[:space:]]*(#|$) ]] && continue
    name=${line%%=*} value=${line#*=}
    case $name in
      RELAY|LISTEN|LOCAL_HOST|LOCAL_PORT|ADB|PACKAGE) printf -v "$name" '%s' "$value" ;;
      *) die "$dir/config: unknown name: $name" ;;
    esac
  done < "$dir/config"
  LOCAL_PORT=${LOCAL_PORT:-$LISTEN}
  [[ $RELAY =~ ^[A-Za-z0-9_] ]] || die "$dir/config: RELAY is missing or wrong"
  [[ $LISTEN =~ ^[0-9]+$ && $LOCAL_PORT =~ ^[0-9]+$ ]] || die "$dir/config: LISTEN and LOCAL_PORT are port numbers"
  at="$LOCAL_HOST:$LOCAL_PORT"
}

# shellcheck disable=SC2086 # ADB may hold a command with its arguments: it is split on purpose
adb_any() { timeout "${LAZARUS_TIMEOUT:-30}" $ADB "$@"; }
control() { ssh -S "$dir/ssh" -O "$1" "$RELAY" 2>&1; }

forward() { # the ssh session with the local forward, one at a time, held by its control socket
  control check >/dev/null && return 0
  rm -f "$dir/ssh" # left by an ssh that was killed: a new one would not take its place
  ssh -f -N -M -S "$dir/ssh" -o BatchMode=yes -o StrictHostKeyChecking=yes -o ExitOnForwardFailure=yes \
    -o ServerAliveInterval=20 -o ServerAliveCountMax=3 -L "$at:127.0.0.1:$LISTEN" "$RELAY" </dev/null >/dev/null \
    || die "no forward to $RELAY (above)"
}

serial_there() { adb_any -s "$at" shell getprop ro.serialno 2>/dev/null </dev/null | tr -d '\r\n'; }

say() { # say TEXT: sends it to the app instead of to adbd, and prints what the app answers; fails on silence
  local answer
  answer=$(timeout "${LAZARUS_TIMEOUT:-30}" bash -c 'exec 3<>"/dev/tcp/$1/$2" && printf "%s" "$3" >&3 && cat <&3' \
    _ "$LOCAL_HOST" "$LOCAL_PORT" "$1" 2>/dev/null) || true # what counts is whether it answered
  [ -n "$answer" ] && printf '%s\n' "$answer"
}

app() { # app WHAT [ARG]: asks the app through adb's shell, which alone may
  local out
  out=$(adb_any -s "$at" shell "am broadcast --include-stopped-packages -n $PACKAGE/io.nebulosa.adblazarus.ShellReceiver --es do '$1'${2:+ --es arg '$2'}" </dev/null | tr -d '\r')
  grep -q '^Broadcast completed: result=0, data=' <<<"$out" || die "app $1: ${out:-no answer}"
  sed -n '/^Broadcast completed: result=0, data="/,$p' <<<"$out" | sed '1s/^Broadcast completed: result=0, data="//; $s/"$//'
}

check() { # exit 0 when adb answers; when it does not, the furthest point that does
  local out word
  if out=$( (forward; connect) 2>&1) && word=$(say '?'); then
    echo "adb: connected at $at"; head -n1 <<<"$word"
    return 0
  fi
  if ! control check >/dev/null; then echo "this computer does not reach the relay: ${out//$'\n'/ }"
  elif word=$(say '?'); then echo "the app answers and adb does not: $(head -n1 <<<"$word")"
  else echo "the relay is there and the phone is not"; fi
  return 1
}

phone_sh() { adb_any -s "$at" shell "$1" </dev/null | tr -d '\r'; }

setup() { # everything the app cannot give itself
  local p
  for p in WRITE_SECURE_SETTINGS POST_NOTIFICATIONS; do phone_sh "pm grant $PACKAGE android.permission.$p"; done
  phone_sh "dumpsys deviceidle whitelist +$PACKAGE" >/dev/null
  phone_sh "cmd appops set $PACKAGE AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore"
  phone_sh "cmd appops set $PACKAGE RUN_ANY_IN_BACKGROUND allow"
  # So that its last-resort alarm may open an empty screen where the vendor refuses every other start.
  phone_sh "cmd appops set $PACKAGE SYSTEM_ALERT_WINDOW allow"
  # Wifi that was switched off comes back by itself when the phone is next near a network it knows.
  phone_sh "settings put global wifi_scan_always_enabled 1; settings put global wifi_wakeup_enabled 1"
  app check
}

trust_wifi() { # Android trusts access points, not networks: the other band of the same router is another one
  local sdk ssid points calls=""
  sdk=$(phone_sh 'getprop ro.build.version.sdk')
  case $sdk in 34|35) ;; *) die "trust-wifi: only checked against Android 14 and 15, and this is SDK $sdk" ;; esac
  ssid=$(phone_sh 'cmd wifi status' | sed -n 's/^Wifi is connected to "\(.*\)"$/\1/p' | head -n1)
  [ -n "$ssid" ] || die "trust-wifi: the phone is not on a wifi network"
  points=$(phone_sh 'cmd wifi start-scan; sleep 6; cmd wifi list-scan-results' | SSID=$ssid python3 -I -c '
import os, re, sys
for line in sys.stdin:
    m = re.match(r"\s*((?:[0-9a-f]{2}:){5}[0-9a-f]{2})\s+\d+\s+\S+\s+\S+\s+(.*?)\s+\[", line)
    if m and m[2] == os.environ["SSID"]:
        print(m[1])')
  [ -n "$points" ] || die "trust-wifi: no access point of that network in the scan"
  # Transaction 4 is IAdbManager.allowWirelessDebugging(always, bssid). It is only heard while wireless debugging
  # is off, so adb drops for a moment: the phone runs this alone, and the app connects again.
  for p in $points; do calls+="service call adb 4 i32 1 s16 $p; "; done
  phone_sh "setsid sh -c 'settings put global adb_wifi_enabled 0; sleep 1; $calls settings put global adb_wifi_enabled 1' >/dev/null 2>&1 &" || true
  sleep 8; wait_for 120 connected_now || die "trust-wifi: adb did not come back in 2 minutes"
  echo "accepted: $(wc -w <<<"$points") access points of this network"
}

connected_now() { (forward; connect) >/dev/null 2>&1; }
wait_for() { local end=$((SECONDS + $1)); shift; until "$@"; do [ $SECONDS -lt $end ] || return 1; sleep 3; done; }
version_there() { phone_sh "dumpsys package $PACKAGE" | sed -n 's/^ *versionName=//p' | head -n1; }
sum() { sha256sum < "$1" | cut -d' ' -f1; }
runs() { connected_now && [ "$(phone_sh "sha256sum \$(pm path $PACKAGE | cut -d: -f2)" | cut -d' ' -f1)" = "$1" ]; }
settled() { runs "$(sum "$1")" || { [ -n "${2:-}" ] && runs "$(sum "$2")"; }; }

update() { # the update arrives through the very tunnel it cuts, so the phone finishes it alone
  local was
  [ -f "${1:-}" ] || die "update: no such file: ${1:-}"
  [ -z "${2:-}" ] || [ -f "$2" ] || die "update: no such file: $2"
  was=$(version_there)
  send_apk "$1" /data/local/tmp/lazarus.apk
  phone_sh 'rm -f /data/local/tmp/lazarus-ok /data/local/tmp/lazarus-back.apk'
  if [ -n "${2:-}" ]; then
    send_apk "$2" /data/local/tmp/lazarus-back.apk
    # By /proc/uptime, which also counts the time the phone is suspended, when a sleep stands still. Nothing here can
    # wake it: past the time, BACK goes in when something else does, the app's own alarm if it has one still.
    phone_sh "setsid sh -c 'read t x < /proc/uptime; end=\$((\${t%%.*} + ${BACK_AFTER:-600})); while [ \${t%%.*} -lt \$end ]; do [ -e /data/local/tmp/lazarus-ok ] && exit; sleep 1; read t x < /proc/uptime; done; [ -e /data/local/tmp/lazarus-ok ] || pm install -r /data/local/tmp/lazarus-back.apk' >/dev/null 2>&1 &"
  fi
  phone_sh "setsid sh -c 'pm install -r /data/local/tmp/lazarus.apk >/data/local/tmp/lazarus.log 2>&1' >/dev/null 2>&1 &" || true
  sleep 5
  wait_for $((${2:+${BACK_AFTER:-600} + }180)) settled "$@" || die "update: version $was is still the one there, or the phone did not come back: $(phone_sh 'cat /data/local/tmp/lazarus.log' 2>&1 || true)"
  if ! runs "$(sum "$1")"; then die "update: it never called home, and the phone went to $(version_there), the way back"; fi
  phone_sh 'touch /data/local/tmp/lazarus-ok; rm -f /data/local/tmp/lazarus.apk'
  echo "updated: $was -> $(version_there)"; app check
}

send_apk() { # through adb's stdin, so an adb inside a container needs no copy of the file
  adb_any -s "$at" exec-in "cat > $2" < "$1"
  [ "$(phone_sh "sha256sum $2" | cut -d' ' -f1)" = "$(sum "$1")" ] || die "$1 did not arrive whole"
}

connect() { # adb connected to this phone and to no other
  local out serial try
  serial=$(serial_there) || serial=""
  # More than once: just after a pairing, or while the app looks for adbd's port, the first try is refused.
  for try in 1 2 3 4; do
    [ -z "$serial" ] || break
    [ "$try" = 1 ] || sleep 4
    adb_any disconnect "$at" >/dev/null 2>&1 || true # a link left from a dropped tunnel; there may be none
    out=$(adb_any connect "$at" 2>&1) || true        # adb's exit says little: what it answers next decides
    serial=$(serial_there) || serial=""
  done
  [ -n "$serial" ] || die "the phone does not answer: ${out:-no word from adb}
  Is remote access on, and connected, on the phone's screen? Is wireless debugging on? Is this computer paired?"
  if [ ! -s "$dir/serial" ]; then
    echo "$serial" > "$dir/serial"
    echo "adb-lazarus-remote: phone $serial recorded" >&2
  elif [ "$serial" != "$(cat "$dir/serial")" ]; then
    adb_any disconnect "$at" >/dev/null
    die "the device at $at is $serial, not $(cat "$dir/serial"): disconnected"
  fi
}

print_link() { # print_link USER: the relay's address as ssh resolves it, its key as this computer already trusts it
  local host port key="" type name
  [[ ${1:-} =~ ^[a-z_][a-z0-9_-]*$ ]] || die "link: name the relay's account for the phone"
  host=$(ssh -G "$RELAY" | awk '$1=="hostname"{print $2}')
  port=$(ssh -G "$RELAY" | awk '$1=="port"{print $2}')
  name=$host; [ "$port" = 22 ] || name="[$host]:$port"
  for type in ecdsa-sha2-nistp256 ssh-rsa; do # the types the app can check
    key=$(ssh-keygen -F "$name" | awk -v t="$type" '$2==t{print $3; exit}')
    [ -z "$key" ] || break
  done
  [ -n "$key" ] || die "known_hosts holds no ecdsa-sha2-nistp256 or ssh-rsa key of $name.
  Read it on the relay itself (/etc/ssh/ssh_host_ecdsa_key.pub) and add it; a key scanned from here proves nothing."
  printf 'adblazarus://tunnel?host=%s&port=%s&user=%s&listen=%s&hostkey=%s\n' "$host" "$port" "$1" "$LISTEN" \
    "$(tr '+/' '-_' <<<"${key%%=*}")"
}

print_keyline() {
  local key
  IFS= read -r key || [ -n "$key" ] || die "keyline: no public key on stdin"
  [[ $key =~ ^ecdsa-sha2-nistp256\ [A-Za-z0-9+/]+=*(\ [A-Za-z0-9@._-]*)?$ ]] || die "keyline: that is not the app's public key"
  printf 'restrict,port-forwarding,permitlisten="127.0.0.1:%s",permitopen="127.0.0.1:1" %s\n' "$LISTEN" "$key"
}

verb=${1:-}; [ $# -eq 0 ] || shift
case $verb in link|keyline|pair|diagnose|up|check|setup|app|trust-wifi|update|adb|status|down) read_config ;; *) usage ;; esac
case $verb in
  link) print_link "$@" ;;
  keyline) print_keyline ;;
  pair)
    [[ ${1:-} =~ ^[0-9]{6}$ ]] || die "pair: give the six digits the phone shows"
    forward
    if [ -n "${2:-}" ]; then say "!$2"$'\n'; fi
    out=$(adb_any pair "$at" "$1" 2>&1) || true
    grep -q '^Successfully paired' <<<"$out" || die "not paired: $out
  The code is good only while the phone shows it, and each one is for a single try."
    echo "$out" ;;
  diagnose) forward; say '?' || die "the relay is there and the phone is not: its app is off, or it has no network" ;;
  check) check ;;
  setup) forward; connect; setup ;;
  app) [ $# -gt 0 ] || usage; forward; connect; app "$@" ;;
  trust-wifi) forward; connect; trust_wifi ;;
  update) forward; connect; update "$@" ;;
  up) forward; connect; echo "$at $(cat "$dir/serial")" ;;
  adb)
    [ $# -gt 0 ] || usage
    case $1 in -s|-d|-e|-t|-H|-P|-L) die "adb: the device is already chosen; drop $1" ;; esac
    forward; connect
    # shellcheck disable=SC2086 # as above
    exec $ADB -s "$at" "$@" ;;
  status)
    if ! control check >/dev/null; then echo "forward: closed"; exit 1; fi
    echo "forward: open, $at"
    serial=$(serial_there) || serial=""
    [ -n "$serial" ] || { echo "phone: no answer"; exit 1; }
    [ "$serial" = "$(cat "$dir/serial" 2>/dev/null)" ] || { echo "phone: ANOTHER device, $serial"; exit 1; }
    echo "phone: $serial" ;;
  down)
    adb_any disconnect "$at" >/dev/null 2>&1 || true # it may not be connected
    if control check >/dev/null; then control exit >/dev/null; fi
    echo "closed" ;;
esac
