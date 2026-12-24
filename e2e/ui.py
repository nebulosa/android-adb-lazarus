"""Hands and eyes for the emulator test: python3 -I ui.py SERIAL see|tap|tap-last|scroll-to REGEX [SECONDS]

Reads the screen with uiautomator and finds the node whose text (or description) matches. `see` prints
the text; `tap` presses its centre; both wait for it to appear. `tap-last` takes the
lowest match, not the first. `scroll-to` swipes up until it does.
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", "-s", sys.argv[1], *args], capture_output=True, text=True, timeout=60).stdout


def nodes():
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = adb("exec-out", "cat", "/sdcard/ui.xml")
    try:
        return list(ET.fromstring(xml[xml.index("<?xml"):]).iter("node"))
    except (ValueError, ET.ParseError):
        return []  # the screen was moving: the caller looks again


def find(pattern):
    seen = []
    for n in reversed(nodes()) if verb == "tap-last" else nodes():
        text = n.get("text") or n.get("content-desc") or ""
        if text:
            seen.append(text)
        if re.search(pattern, text):
            return n, text, seen
    return None, None, seen


verb, pattern = sys.argv[2], sys.argv[3]
end = time.time() + float(sys.argv[4] if len(sys.argv) > 4 else 20)
while True:
    node, text, seen = find(pattern)
    if node is not None:
        break
    if time.time() > end:
        sys.exit("ui: nothing like %r on the screen, which says: %s" % (pattern, " | ".join(seen)[:1500]))
    if verb == "scroll-to":
        adb("shell", "input", "swipe", "500", "1500", "500", "700", "300")
    time.sleep(1)
if verb in ("tap", "tap-last"):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
print(text)
