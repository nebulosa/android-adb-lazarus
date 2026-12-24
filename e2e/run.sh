#!/usr/bin/env bash
# The whole way, in three containers and with no phone: the real adb client and the real script on the
# "computer", a real sshd with remote/sshd-relay.conf on the "relay", and the app's own tunnel code on the
# "phone", in front of a stand-in for adbd. Run: bash e2e/run.sh   (needs docker; about 3 minutes)
set -euo pipefail
cd "$(dirname "$0")/.."
N=lazarus-e2e-$$ IMAGE=lazarus-e2e
WORK=$(mktemp -d)
cleanup() { docker rm -f $N-relay $N-phone $N-computer >/dev/null 2>&1 || true; docker network rm $N >/dev/null 2>&1 || true; rm -rf "$WORK"; }
trap cleanup EXIT
start=$(date +%s) n=0 failed=0

ok() { # ok NAME COMMAND…: the command succeeds
  local name=$1; shift; n=$((n + 1))
  if "$@" > "$WORK/out" 2>&1; then echo "ok   $name"; else echo "FAIL $name"; sed 's/^/     /' "$WORK/out"; failed=$((failed + 1)); fi
}
refused() { # refused NAME WHY COMMAND…: it fails, and its output says WHY
  local name=$1 why=$2; shift 2; n=$((n + 1))
  if "$@" > "$WORK/out" 2>&1; then echo "FAIL $name: it was allowed"; sed 's/^/     /' "$WORK/out"; failed=$((failed + 1))
  elif grep -qE "$why" "$WORK/out"; then echo "ok   $name"
  else echo "FAIL $name: it failed for another reason"; sed 's/^/     /' "$WORK/out"; failed=$((failed + 1)); fi
}
on() { local who=$1; shift; docker exec -i "$N-$who" "$@"; }
within() { # within SECONDS COMMAND…: it succeeds before then
  local end=$((SECONDS + $1)); shift
  until "$@" >/dev/null 2>&1; do [ $SECONDS -lt $end ] || { "$@"; return 1; }; sleep 0.5; done
}
same() { [ "$1" = "$2" ] || { echo "wanted «$1», got «$2»"; return 1; }; }

docker build -q --target machines -t $IMAGE - < e2e/Dockerfile >/dev/null
docker network create $N >/dev/null
docker run -d --name $N-relay --network $N --network-alias relay --cpus 0.5 $IMAGE sleep infinity >/dev/null
docker run -d --name $N-phone --network $N --cpus 1 -v "$PWD/app:/app" -v "$PWD/e2e:/e2e:ro" $IMAGE sleep infinity >/dev/null
docker run -d --name $N-computer --network $N --cpus 0.5 -v "$PWD/remote:/remote:ro" -v "$PWD/e2e:/e2e:ro" $IMAGE sleep infinity >/dev/null

# ---- the three machines
on relay ssh-keygen -q -A
on relay sh -c 'cat > /etc/ssh/sshd_config.d/20-adbrelay.conf' < remote/sshd-relay.conf
on phone sh /app/test.sh compile
JAVA="java -Djdk.util.jar.enableMultiRelease=false -cp /app/build/test-classes:$(on phone sh /app/jsch.sh) io.nebulosa.adblazarus.tunnel.TunnelMain"
on phone mkdir /state
KEY=$(on phone $JAVA key /state)
on phone chmod 600 /state/key.pem
on phone ssh-keygen -q -t ed25519 -N '' -f /state/stranger

on computer sh -c 'mkdir -p -m 700 /root/.ssh /root/p && ssh-keygen -q -t ed25519 -N "" -f /root/.ssh/id_ed25519
  printf "RELAY=driver@relay\nLISTEN=4040\n" > /root/p/config'
on computer cat /root/.ssh/id_ed25519.pub | on relay sh -c 'install -d -m 700 -o driver /home/driver/.ssh && cat > /home/driver/.ssh/authorized_keys'
for t in ecdsa rsa ed25519; do on relay cat /etc/ssh/ssh_host_${t}_key.pub; done | sed 's/^/relay /' | tee "$WORK/known" | on computer sh -c 'cat > /root/.ssh/known_hosts'
on phone sh -c 'mkdir -p -m 700 /root/.ssh; cat > /root/.ssh/known_hosts' < "$WORK/known"
remote() { on computer env LAZARUS_REMOTE_DIR=/root/p LAZARUS_TIMEOUT=15 /remote/adb-lazarus-remote.sh "$@"; }
remote keyline <<<"$KEY" | on relay sh -c 'cat > /etc/ssh/adbrelay.keys; chmod 644 /etc/ssh/adbrelay.keys'
sshd() { on relay sh -c '/usr/sbin/sshd -t && /usr/sbin/sshd -E /var/log/sshd.log'; }
sshd
on phone sh -c 'printf "%s" "$1" > /state/link' _ "$(remote link adbrelay)"

# ---- what the phone's key may do on the relay, tried with ssh itself
relay_ssh() { on phone timeout 10 ssh -i /state/key.pem -o BatchMode=yes -o IdentitiesOnly=yes -o ExitOnForwardFailure=yes "$@"; }
listening() { on relay sh -c "ss -Hltn 'sport = :$1' | grep -q 127.0.0.1:$1"; }
free() { ! listening "$1"; }
allowed_forward() { relay_ssh -f -N -R 127.0.0.1:4040:127.0.0.1:9 adbrelay@relay && listening 4040 && on phone pkill -x ssh && within 5 free 4040; }
ok "the key may listen on its port" allowed_forward
refused "a shell is refused" 'session request failed|open failed' relay_ssh adbrelay@relay
refused "a command is refused" 'session request failed|open failed' relay_ssh adbrelay@relay id
refused "a terminal is refused" 'session request failed|open failed' relay_ssh -tt adbrelay@relay
refused "sftp is refused" 'session request failed|open failed|Connection closed' on phone timeout 10 sftp -i /state/key.pem -b /dev/null -o IdentitiesOnly=yes adbrelay@relay
refused "another port is refused" 'remote port forwarding failed' relay_ssh -N -R 127.0.0.1:4041:127.0.0.1:9 adbrelay@relay
refused "its port on every address is refused" 'remote port forwarding failed' relay_ssh -N -R 0.0.0.0:4040:127.0.0.1:9 adbrelay@relay
refused "a socket file is refused" 'remote port forwarding failed|forwarding failed' relay_ssh -N -R /tmp/s:127.0.0.1:9 adbrelay@relay
refused "a way into the relay's network is refused" 'open failed|forwarding failed' relay_ssh -W 127.0.0.1:22 adbrelay@relay
refused "another key is refused" 'Permission denied' on phone timeout 10 ssh -i /state/stranger -o BatchMode=yes -o IdentitiesOnly=yes -N adbrelay@relay

# ---- the tunnel
gone() { on phone pkill -f "$1" || true; within 5 not_running "$1"; } # each its own exec: a shell naming it would be hit too
not_running() { ! on phone pgrep -f "$1"; }
adbd() { gone '^python3 .*fake_adbd'; on phone sh -c "nohup python3 -I /e2e/fake_adbd.py $1 $2 $3 >> /state/adbd.log 2>&1 &"; }
phone() { on phone sh -c "echo '$*' > /state/in"; }
tunnel() { # tunnel LINK_FILE: the app's tunnel, with a fifo for its stdin and its states in a log
  gone '^java .*TunnelMain run'
  on phone sh -c "rm -f /state/in; mkfifo /state/in; : > /state/log
    nohup sh -c 'exec 3<>/state/in; exec $JAVA run /state \"\$(cat $1)\" 5000 <&3' > /state/log 2>&1 &"
  within 10 on phone test -p /state/in
}
last() { grep -qE "$1" <<<"$(on phone tail -n1 /state/log)" || { on phone tail -n5 /state/log; return 1; }; }
serial() { same FAKE1 "$(remote adb shell getprop ro.serialno | tr -d '\r')"; }

tunnel /state/link
ok "the tunnel connects" within 15 last ' CONNECTED '
refused "adb gets no phone while no adbd is there" 'the phone does not answer' remote up
ok "and the phone says why" within 20 last 'no port of this phone answers as adbd'
diagnosis() { remote diagnose > "$WORK/diagnosis"; grep -E "$1" "$WORK/diagnosis"; }
ok "a diagnosis can be asked for" diagnosis '^[0-9:]+ asked 31001 ports of loopback from 30000 in [0-9]+ ms: open none'
adbd FAKE1 37001 37002
ok "adb reaches the phone, whose port nobody announced" within 60 serial
ok "the diagnosis names it" diagnosis '37001=ADB'
tail -n 3 "$WORK/diagnosis" | sed 's/^/     /'
ok "status says so" remote status
blob=$(python3 -I e2e/fake_adbd.py blob)
down() { same "$blob" "$(remote adb exec-out blob | sha256sum | cut -d' ' -f1)"; }
ok "8 MB arrive from the phone unchanged" down
head -c $((3 * 1024 * 1024)) /dev/urandom > "$WORK/up"
up() { same "$(sha256sum < "$WORK/up" | cut -d' ' -f1)" "$(on computer sh -c 'cat > /tmp/up; { cat /tmp/up; sleep 5; } | LAZARUS_REMOTE_DIR=/root/p /remote/adb-lazarus-remote.sh adb exec-in sink; adb -P 5038 devices >/dev/null' < "$WORK/up" >/dev/null; on phone grep -oE '^sink [0-9a-f]{64}' /state/adbd.log | tail -n1 | cut -d' ' -f2)"; }
ok "3 MB reach the phone unchanged" up
refused "pairing reaches the fake, which cannot pair" 'not paired' remote pair 123456
ok "pairing went to the pairing port, as TLS" within 5 on phone grep -q '^pairing first byte 0x16' /state/adbd.log
on phone sh -c ': > /state/adbd.log'
refused "with the port typed too" 'not paired' remote pair 123456 37002
ok "it went there first" diagnosis 'pairing port typed by hand: 37002'
ok "as TLS" within 5 on phone grep -q '^pairing first byte 0x16' /state/adbd.log

# ---- it changes, breaks and comes back
adbd FAKE1 38001 38002
ok "adb follows adbd to a new port" within 60 serial
again() { [ "$(on phone grep -c ' CONNECTED open=0 error=$' /state/log)" -gt "$1" ]; }
sessions() { on phone grep -c ' CONNECTED open=0 error=$' /state/log || true; }
was=$(sessions); on relay pkill -KILL -u adbrelay; sleep 1
ok "a session cut by the relay is noticed at once" on phone sh -c "tail -n 6 /state/log | grep -E ' (WAITING|CONNECTING) .*session with the relay ended'"
ok "and comes back" within 20 again "$was"
ok "with adb" within 40 serial
was=$(sessions); on relay pkill -STOP -u adbrelay; phone check # half open: the relay's side is there and answers nothing
ok "a session that no longer answers is found out by a check" within 25 last 'did not answer a check|did not give port|CONNECTING'
sleep 12; ok "its port is still held by the dead session" listening 4040
on relay pkill -KILL -u adbrelay # as the relay's own ClientAlive does within 80 s
ok "and is taken as soon as it is free" within 80 again "$was"
ok "with adb" within 40 serial
was=$(sessions); docker network disconnect $N $N-phone; t=$SECONDS
ok "a lost network is noticed" within 40 last ' (WAITING|CONNECTING) '
sleep 5; docker network connect $N $N-phone; phone network
ok "and the tunnel comes back" within 150 again "$was"
echo "     ($((SECONDS - t)) s after the cable was pulled, 5 s of them noticed and unplugged)"
ok "with adb" within 40 serial
was=$(sessions); on relay pkill -x sshd; sleep 3; sshd
ok "a restarted relay gets its tunnel back" within 60 again "$was"
ok "with adb" within 40 serial

# ---- the one command to run at any time
ok "check: all is well" remote check
on computer pkill -KILL -x ssh; ok "a forward that was killed is made again" remote check
phone stop; within 5 free 4040
refused "check: no phone, and it says so" 'the relay is there and the phone is not' remote check
phone start; within 40 listening 4040
ok "check: it is back" remote check

# ---- off means off
phone stop
ok "switched off, the relay's port closes at once" within 3 free 4040
ok "and the phone says it is off" last ' OFF open=0 '
refused "adb no longer reaches it" 'the phone does not answer' remote adb shell getprop ro.serialno
phone start
ok "switched on again, it is back" within 40 serial

# ---- the wrong machine at either end
adbd OTHER2 38001 38002
refused "a device with another serial is refused" 'is OTHER2, not FAKE1' within 20 remote up
adbd FAKE1 38001 38002; ok "the right one is taken again" within 40 serial
accepted() { on relay grep -c 'Accepted publickey for adbrelay' /var/log/sshd.log; }
gone '^java .*TunnelMain run'; within 10 free 4040
on relay sh -c 'ssh-keygen -q -t ecdsa -N "" -f /tmp/other; cut -d" " -f2 /tmp/other.pub' | tr -d '\n=' | tr '+/' '-_' > "$WORK/other"
on phone sh -c 'sed "s/hostkey=.*/hostkey=$(cat)/" /state/link > /state/badlink' < "$WORK/other"
was=$(accepted); tunnel /state/badlink
ok "a relay with another host key is refused" within 15 last 'WAITING .*host key is NOT the pinned one'
ok "before the phone showed it its key" same "$was" "$(accepted)"
ok "and nothing listens" free 4040

# ---- revoked in one step
tunnel /state/link; within 15 last ' CONNECTED '
on relay sh -c 'rm /etc/ssh/adbrelay.keys; pkill -KILL -u adbrelay'
ok "a revoked key is refused" within 20 last "WAITING .*does not take this phone's key"
ok "and its port is closed" free 4040
ok "down closes the forward" remote down
refused "and status says so" 'forward: closed' remote status

s=$(($(date +%s) - start))
echo "$n end-to-end checks, $failed failed, $((s / 60)) min $((s % 60)) s"
[ $failed = 0 ]
