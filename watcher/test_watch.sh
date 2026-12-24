#!/usr/bin/env bash
# Tests for the functions of adb-lazarus-watch.sh, with adb replaced by a stub (no phone, no network).
# Run: bash watcher/test_watch.sh
here=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
LAZARUS_DIR=$(mktemp -d); export LAZARUS_DIR; trap 'rm -rf "${LAZARUS_DIR:?}"' EXIT
# shellcheck source=adb-lazarus-watch.sh
source "$here/adb-lazarus-watch.sh" # defines the functions; the watch loop runs only when the script is executed
fails=0
check() { # check <name> <got> <wanted>
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: got «$2», wanted «$3»"; fails=$((fails + 1)); fi
}
phone_linked() { # stub adb: one linked device at <ip:port> that answers with <serial>
  eval "adb() { case \"\$*\" in
    devices) printf 'List of devices attached\n$1\tdevice\n\n' ;;
    *'getprop ro.serialno') echo '$2' ;;
  esac; }"
}

# The first link records the serial and logs it. That log line once leaked into the value of connected(),
# and the watcher then filed the phone's own MAC under the other devices (2026-12-07).
phone_linked 192.168.1.23:5555 SERIAL123
check "connected prints only the address at the first link" "$(connected 2>/dev/null)" "192.168.1.23:5555"
check "the first link records the serial" "$(cat "$LAZARUS_DIR/serial")" "SERIAL123"
check "connected prints the address on later rounds" "$(connected 2>/dev/null)" "192.168.1.23:5555"

phone_linked 192.168.1.40:5555 ANOTHER
check "a device with another serial is not the phone" "$(connected 2>/dev/null)" ""

printf '2026-12-07T00:35:01Z some log line\n192.168.1.8:5555\n' > "$LAZARUS_DIR/address"
last_address; check "a damaged state file gives no last address" "$last_ip:$last_port" ":"
echo "192.168.1.8:39415" > "$LAZARUS_DIR/address"
last_address; check "a good state file gives the last address" "$last_ip:$last_port" "192.168.1.8:39415"

# With no LAZARUS_DIR the state lives in the user's cache folder: all of it is learned again at the next link.
home="$LAZARUS_DIR/home"
check "the state folder defaults to ~/.cache" \
  "$(unset LAZARUS_DIR XDG_CACHE_HOME; HOME=$home; source "$here/adb-lazarus-watch.sh"; echo "$dir")" \
  "$home/.cache/adb-lazarus"
check "the state folder follows XDG_CACHE_HOME" \
  "$(unset LAZARUS_DIR; XDG_CACHE_HOME=$home/xdg; source "$here/adb-lazarus-watch.sh"; echo "$dir")" \
  "$home/xdg/adb-lazarus"

# A phone that adb reaches only at the "ip:port" pairs it is said to answer on, kept in files because the watcher
# calls adb from subshells. A `tcpip` restarts adbd: it cuts every link and leaves the pairs of `answers-after`.
fake="$LAZARUS_DIR/fake"; mkdir "$fake"
# What it says of 5555 is the kernel's list of sockets (here with one of wireless debugging, and with a connection
# of another program to some 5555), and the property that `adb tcpip` sets.
sockets='  sl  local_address                         remote_address                        st tx_queue
   0: 00000000000000000000000000000000:9929 00000000000000000000000000000000:0000 0A 00000000:00000000
   1: 1701A8C0:C350 0801A8C0:15B3 01 00000000:00000000'
listens='   2: 00000000000000000000000000000000:15B3 00000000000000000000000000000000:0000 0A 00000000:00000000'
phone() { # phone <its own ip> <5555 open: listed|property|both|no|0> <pairs it answers on> [pairs after a tcpip]
  echo "$1" > "$fake/ip"; echo "$2" > "$fake/fixed"; tr ' ' '\n' <<<"$3" > "$fake/answers"
  tr ' ' '\n' <<<"${4:-}" > "$fake/answers-after"; : > "$fake/links"; : > "$fake/calls"
}
adb() {
  echo "$*" >> "$fake/calls"
  case "$*" in
    devices) sed 's/$/\tdevice/' "$fake/links" ;;
    "connect "*) if grep -qxF "$2" "$fake/links"; then echo "already connected to $2"
      elif grep -qxF "$2" "$fake/answers"; then echo "$2" >> "$fake/links"; echo "connected to $2"
      else echo "failed to connect to $2"; fi ;;
    "disconnect "*) sed -i "/^$2\$/d" "$fake/links" ;;
    "-s "*) grep -qxF "$2" "$fake/links" || return 1
      case "$*" in
        *" tcpip 5555") echo both > "$fake/fixed"; : > "$fake/links"; cp "$fake/answers-after" "$fake/answers" ;;
        *ro.serialno*) echo SERIAL123 ;;
        *adb.tcp.port*) echo "$sockets"
          case $(cat "$fake/fixed") in
            listed) echo "$listens"; echo ;; both) echo "$listens"; echo 5555 ;; property) echo 5555 ;; no) echo ;; 0) echo 0 ;;
          esac ;;
        *"ip -4 -o addr"*) echo "30: wlan0    inet $(cat "$fake/ip")/24 brd 192.168.1.255 scope global wlan0" ;;
      esac ;;
  esac
}
sleep() { :; }
timeout() { return 1; } # the knock on 5555 before the move: no network here, and what decides is what adb answers
restarts() { grep -c ' tcpip ' "$fake/calls"; }
outcome() { # outcome <last address>: one reconnection from it; the restarts of adbd, the state, the links left
  echo "$1" > "$LAZARUS_DIR/address"
  reconnect 2>/dev/null; echo "$? $(restarts) $(cat "$LAZARUS_DIR/address") $(tr '\n' ' ' < "$fake/links")"
}

# Through a port forward (172.18.0.1:15555 -> the phone's 5555) the port connected to says nothing of the phone's:
# each reconnection sent `tcpip 5555`, which cut the link, and the next round did it again (2026-12-24).
phone 192.168.1.23 both "172.18.0.1:15555" "172.18.0.1:15555"
check "a forward to a phone on 5555 is left alone" "$(outcome 172.18.0.1:15555)" "0 0 172.18.0.1:15555 172.18.0.1:15555 "
phone 192.168.1.23 no "172.18.0.1:15555"
check "a forward to a random port is not cut by moving that port" "$(outcome 172.18.0.1:15555)" "0 0 172.18.0.1:15555 172.18.0.1:15555 "
phone 192.168.1.23 no "192.168.1.23:39415" "192.168.1.23:5555"
check "a phone with no fixed port gets it, and the link moves there" "$(outcome 192.168.1.23:39415)" "0 1 192.168.1.23:5555 192.168.1.23:5555 "
phone 192.168.1.23 0 "192.168.1.23:39415" "192.168.1.23:5555"
check "nor has one after adb usb, which leaves a 0" "$(outcome 192.168.1.23:39415)" "0 1 192.168.1.23:5555 192.168.1.23:5555 "
phone 192.168.1.23 both "192.168.1.23:39415 192.168.1.23:5555"
check "a phone already on 5555 is not restarted, only moved to" "$(outcome 192.168.1.23:39415)" "0 0 192.168.1.23:5555 192.168.1.23:5555 "
phone 192.168.1.23 listed "192.168.1.23:39415 192.168.1.23:5555"
check "nor one that listens there with the property empty" "$(outcome 192.168.1.23:39415)" "0 0 192.168.1.23:5555 192.168.1.23:5555 "
phone 192.168.1.23 property "192.168.1.23:39415 192.168.1.23:5555"
check "nor one that only the property tells of" "$(outcome 192.168.1.23:39415)" "0 0 192.168.1.23:5555 192.168.1.23:5555 "
phone 192.168.1.23 both "192.168.1.23:39415"
check "a fixed port that cannot be reached costs neither the link nor the address" "$(outcome 192.168.1.23:39415)" "0 0 192.168.1.23:39415 192.168.1.23:39415 "
phone 192.168.1.23 no "192.168.1.23:39415" "192.168.1.23:39415"
check "nor does one that was just opened" "$(outcome 192.168.1.23:39415)" "0 1 192.168.1.23:39415 192.168.1.23:39415 "
phone 192.168.1.23 no "192.168.1.23:39415" ""
check "a phone that does not come back keeps its address and is not called linked" "$(outcome 192.168.1.23:39415)" "1 1 192.168.1.23:39415 "

# Behind a forward the address of the link is not the phone's, so the phone's own MAC on the LAN would be filed
# under the other devices, which are never tried.
net() { echo "$*" >> "$fake/net"; }
learned_from() { : > "$fake/net"; adb connect "$1" >/dev/null; learn_lan "$1" 2>/dev/null; cat "$fake/net"; }
phone 192.168.1.23 both "172.18.0.1:15555 192.168.1.23:5555"
check "the LAN is not learned through a forward" "$(learned_from 172.18.0.1:15555)" ""
check "it is learned from the phone's own address" "$(learned_from 192.168.1.23:5555)" "learn $LAZARUS_DIR 192.168.1.23"

exit $((fails > 0))
