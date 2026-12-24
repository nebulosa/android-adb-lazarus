"""A stand-in for a phone's adbd, for the real adb client: python3 -I fake_adbd.py SERIAL PORT PAIRING_PORT

It speaks the plain adb protocol (no TLS: what is tested is the way there), but answers the app's own
greeting with STLS, as wireless debugging does. Services: `getprop
ro.serialno`, `exec:blob` (8 MB of known bytes), `exec:sink` (answers with the SHA-256 of what it is
sent, once 3 MB arrived), `exec:echo` (each message back at once). On PAIRING_PORT it writes down
the first byte of a TLS hello and answers with an alert. Everything it sees is a line on stdout.
"""
import hashlib
import socket
import struct
import sys
import threading

MAX = 256 * 1024
SINK = 3 * 1024 * 1024


def blob():
    out = bytearray()
    h = b"adb-lazarus"
    while len(out) < 8 * 1024 * 1024:
        h = hashlib.sha256(h).digest()
        out += h * 32
    return bytes(out)


def exactly(s, n):
    buf = b""
    while len(buf) < n:
        part = s.recv(n - len(buf))
        if not part:
            raise EOFError
        buf += part
    return buf


def receive(s):
    cmd, a, b, size, _, _ = struct.unpack("<4sIIIII", exactly(s, 24))
    return cmd, a, b, exactly(s, size)


def send(s, cmd, a, b, data=b""):
    magic = struct.unpack("<I", cmd)[0] ^ 0xFFFFFFFF
    s.sendall(struct.pack("<4sIIIII", cmd, a, b, len(data), sum(data) & 0xFFFFFFFF, magic) + data)


def serve(s, serial):
    streams = {}  # our id -> [the client's id, what is left to send, the sink or None, echo]
    ids = 0
    try:
        while True:
            cmd, a, b, data = receive(s)
            if cmd == b"CNXN" and data == b"host::":  # the app asking who listens here
                send(s, b"STLS", 0x01000000, 0)
                return
            if cmd == b"CNXN":
                send(s, b"CNXN", 0x01000001, MAX, b"device::ro.product.name=fake;ro.product.model=Fake;ro.product.device=fake;features=cmd")
            elif cmd == b"OPEN":
                ids += 1
                name = data.rstrip(b"\0").decode()
                print("open", name, flush=True)
                todo, sink, echo = b"", None, False
                if name == "shell:getprop ro.serialno":
                    todo = serial.encode() + b"\n"
                elif name == "exec:blob":
                    todo = blob()
                elif name == "exec:sink":
                    sink = bytearray()
                elif name == "exec:echo":
                    echo = True
                else:
                    send(s, b"CLSE", 0, a)
                    continue
                streams[ids] = [a, todo, sink, echo]
                send(s, b"OKAY", ids, a)
                advance(s, streams, ids)
            elif cmd == b"OKAY":
                advance(s, streams, b)
            elif cmd == b"WRTE" and b in streams:
                st = streams[b]
                send(s, b"OKAY", b, st[0])
                if st[3]:
                    send(s, b"WRTE", b, st[0], data)
                elif st[2] is not None:
                    st[2] += data
                    if len(st[2]) >= SINK:
                        print("sink", hashlib.sha256(st[2]).hexdigest(), flush=True)
                        st[1], st[2] = hashlib.sha256(st[2]).hexdigest().encode() + b"\n", None
                        advance(s, streams, b)
            elif cmd == b"CLSE":
                streams.pop(b, None)
    except (EOFError, ConnectionError):
        print("closed", flush=True)
    finally:
        s.close()


def advance(s, streams, i):
    st = streams.get(i)
    if st is None or st[2] is not None or st[3]:
        return
    if st[1]:
        part, st[1] = st[1][:MAX], st[1][MAX:]
        send(s, b"WRTE", i, st[0], part)
    else:
        send(s, b"CLSE", i, st[0])
        del streams[i]


def listen(port, each):
    srv = socket.create_server(("127.0.0.1", port))
    while True:
        c, _ = srv.accept()
        threading.Thread(target=each, args=(c,), daemon=True).start()


def pairing(c):
    first = c.recv(1)[0]
    if first == 0x16:
        print("pairing first byte 0x%02x" % first, flush=True)
    c.sendall(b"\x15\x03\x01\x00\x02\x02\x46")  # a TLS alert: it cannot pair
    c.close()


if __name__ == "__main__":
    if sys.argv[1] == "blob":
        print(hashlib.sha256(blob()).hexdigest())
        sys.exit()
    threading.Thread(target=listen, args=(int(sys.argv[3]), pairing), daemon=True).start()
    listen(int(sys.argv[2]), lambda c: serve(c, sys.argv[1]))
