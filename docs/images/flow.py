#!/usr/bin/env python3
"""Draws the picture on top of ADB Lazarus's README, light and dark.  flow.py OUT_DIR"""
import sys
THEMES = {
    'light': dict(card='#F6F8FA', line='#D1D9E0', text='#1F2328', muted='#59636E', bad='#CF222E', good='#1A7F37', link='#8C959F'),
    'dark': dict(card='#151B23', line='#3D444D', text='#F0F6FC', muted='#9198A1', bad='#F85149', good='#3FB950', link='#6E7681'),
}
FONT = "-apple-system,BlinkMacSystemFont,'Segoe UI','Noto Sans',Helvetica,Arial,sans-serif"

def panel(x, title, rows, t):
    s = f'<rect x="{x}" y="1" width="348" height="258" rx="16" fill="{t["card"]}" stroke="{t["line"]}" stroke-width="1.5"/>'
    s += f'<text x="{x+28}" y="42" font-size="18" fill="{t["muted"]}">{title}</text>'
    s += f'<path d="M{x+38} 100V178" stroke="{t["link"]}" stroke-width="2" stroke-dasharray="3 5"/>'
    for y, kind, head, sub in rows:
        s += f'<circle cx="{x+38}" cy="{y-7}" r="10" fill="{t[kind]}"/>'
        s += (f'<path d="M{x+34} {y-11}l8 8m0-8l-8 8" ' if kind == 'bad' else f'<path d="M{x+33.5} {y-7}l3.2 3.2 6-6.2" fill="none" ')
        s += 'stroke="#fff" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"/>'
        s += f'<text x="{x+62}" y="{y}" font-size="23" font-weight="600" fill="{t["text"]}">{head}</text>'
        s += f'<text x="{x+62}" y="{y+28}" font-size="19" fill="{t["muted"]}">{sub}</text>'
    return s

for name, t in THEMES.items():
    s = f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 760 260" width="760" height="260" font-family="{FONT}">'
    s += panel(1, 'On the phone', [(92, 'bad', 'Reboot or new wifi', 'Android turns debugging off'), (190, 'good', 'ADB Lazarus', 'turns it back on')], t)
    s += panel(411, 'On the computer', [(92, 'bad', 'Phone out of reach', 'new address, new port'), (190, 'good', 'The watcher', 'finds it and connects adb')], t)
    s += f'<path d="M359 130h38m-11-10l11 10-11 10" fill="none" stroke="{t["link"]}" stroke-width="3" stroke-linecap="round" stroke-linejoin="round"/></svg>'
    open(f'{sys.argv[1]}/hero-{name}.svg', 'w').write(s + '\n')
