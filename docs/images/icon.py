#!/usr/bin/env python3
"""Draws ADB Lazarus's icon, the bug wrapped in burial linen: docs/images/icon.svg and the app's drawables in app/res.
The build does not need it, only a change of the drawing does: pip install skia-pathops fonttools; icon.py [REPO]
Own geometry, with no figure of anybody else's. Canvas 108, centre 54,54, as Android's adaptive icons."""
import math
import pathlib
import sys
import pathops
from fontTools.misc.transform import Transform
from fontTools.pens.basePen import BasePen
from fontTools.pens.recordingPen import RecordingPen
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.svgLib.path import parse_path

OP = pathops.PathOp


# ---- shapes
def clean(p):
    q = pathops.Path(p); q.convertConicsToQuads(); q.simplify(fix_winding=True, keep_starting_points=False); return q
def P(d):
    p = pathops.Path(); parse_path(d, p.getPen(glyphSet=None)); return clean(p)
def tr(p, s, dx=0, dy=0, sx=1):
    q = pathops.Path(); t = Transform().translate(54 + dx, 54 + dy).scale(s * sx, s).translate(-54, -54)
    p.draw(TransformPen(q.getPen(glyphSet=None), t)); return clean(q)
def op(a, b, o): return clean(pathops.op(a, b, o, fix_winding=True))
def U(a, *bs):
    for b in bs: a = op(a, b, OP.UNION)
    return a
def D(a, *bs):
    for b in bs: a = op(a, b, OP.DIFFERENCE)
    return a
def I(a, b): return op(a, b, OP.INTERSECTION)
def stroke(p, w):
    q = pathops.Path(p); q.stroke(w, pathops.LineCap.ROUND_CAP, pathops.LineJoin.ROUND_JOIN, 4); return clean(q)
def line(d, w):
    p = pathops.Path(); parse_path(d, p.getPen(glyphSet=None)); return stroke(p, w)
def grow(p, r): return U(p, stroke(p, 2 * r))
def shrink(p, r): return D(p, stroke(p, 2 * r))
def soft(p, r): return grow(shrink(p, r), r)  # rounds the outer corners
def ell(cx, cy, rx, ry): return P(f"M{cx-rx} {cy}A{rx} {ry} 0 1 1 {cx+rx} {cy}A{rx} {ry} 0 1 1 {cx-rx} {cy}Z")
def arc(cx, cy, r, a0, a1, t):
    q = lambda a, k=r: (cx + k * math.cos(math.radians(a)), cy - k * math.sin(math.radians(a)))
    n = max(2, int((a1 - a0) / 20) + 1)
    w = P("M" + "L".join(f"{x} {y}" for x, y in [(cx, cy)] + [q(a0 + (a1 - a0) * i / n, r * 1.5) for i in range(n + 1)]) + "Z")
    ring = D(ell(cx, cy, r + t / 2, r + t / 2), ell(cx, cy, r - t / 2, r - t / 2))
    return U(I(ring, w), *[ell(*q(a), t / 2, t / 2) for a in (a0, a1)])


# ---- colours: a string, or a gradient from a to b
def G(c1, c2, a, b, mid=None): return dict(a=a, b=b, s=[(0, c1)] + ([mid] if mid else []) + [(1, c2)])
def V(c1, c2, y0, y1): return G(c1, c2, (54, y0), (54, y1))
def H(c1, c2, x0, x1, mid=None): return G(c1, c2, (x0, 54), (x1, 54), mid)


def shadow(p, c, dy, blur, o, n, clip=None):
    """A soft shadow with no blur, which a vector drawable lacks: n copies from large to small, each of them faint."""
    out = []; q = tr(p, 1, dy=dy)
    for i in range(n):
        t = 1 - 2 * i / (n - 1); r = blur * abs(t) ** 1.5 * (1 if t > 0 else -1)
        s = grow(q, r) if r > .05 else shrink(q, -r) if r < -.05 else q
        s = I(s, clip) if clip else s
        if d(s): out.append((s, c, 1 - (1 - o) ** (1 / n)))
    return out


# ---- the bug
def bug(copies):
    at = lambda p: tr(p, 1.04, dy=-1.5)
    belly = at(soft(D(ell(54, 60, 15.5, 18.5), P("M-20 -20H130V47.5H-20Z")), 2))
    chest = at(soft(P("M39.5 47.5C38.5 38.5 45 35 54 35S69.5 38.5 68.5 47.5Q54 51 39.5 47.5Z"), 1.2))
    head = at(soft(P("M45.5 36.5L46.5 30L50 32L54 28.5L58 32L61.5 30L62.5 36.5Q54 33.5 45.5 36.5Z"), .7))
    legs = U(*[line(q, 3.2) for q in ("M42 41L34.5 36.5L37.5 26.5", "M41 54L31 52.5L26.5 59.5", "M43 68L35 72.5L35.5 82")])
    legs = at(U(legs, tr(legs, 1, sx=-1)))
    body = grow(belly, .9); strips, linen = [], []
    for yl, yr, h, dark in ((77.5, 74, 11, 1), (71, 75, 6.5, 0), (51.5, 48, 6.2, 1), (45.5, 49.5, 6, 0), (42, 40, 6, 1)):
        m = (yl + yr) / 2 + 2.5
        p = I(P(f"M20 {yl}Q54 {m} 88 {yr}V{yr+h}Q54 {m+h} 20 {yl+h}Z"), body); strips.append(p)
        linen += shadow(p, "#4a2408", 1.2, 1.4, .5, 3, body)
        linen.append((p, H("#f6dfb8", "#c99a64", 38, 71, (.5, "#efd0a0")) if dark else H("#fffdf6", "#e6c08e", 38, 71, (.5, "#fff0d4"))))
    x, y, s = 54.5, 64.5, .84
    prompt = U(line(f"M{x-7*s} {y-5*s}L{x-1.5*s} {y}L{x-7*s} {y+5*s}", 3.4), line(f"M{x+1.5*s} {y+5*s}H{x+7.5*s}", 3.4))
    right = soft(P("M66 72C74 68 77 75 85 70L87.5 76.5C80 82 75 76 67.5 80Z"), .8)
    left = soft(P("M41 46C33 44 31 51 25.5 47L22.5 52.5C29 58 33 51 40.5 53Z"), .8)
    front = (shadow(U(belly, chest, legs, right, left), "#00303a", 2.4, 4, .34, copies)
             + [(legs, "#5a1c3c"), (left, H("#fff0d4", "#cfa06a", 24, 41)), (right, H("#cfa06a", "#fff0d4", 67, 82)),
                (body, V("#2a1a48", "#140b2c", 44, 80))]
             + shadow(prompt, "#ffd45a", 0, 2.4, .35, copies) + [(prompt, "#ffe27a")] + linen
             + [(chest, G("#ff7a5a", "#b8264a", (42, 36), (66, 52))), (head, "#7d1a40"),
                (arc(54, 59, 20, 72, 108, 1.5), "#ffc2a8", .7)])
    ends = U(right, left)
    mono = U(D(body, prompt, stroke(U(*strips), 1.2)), *[shrink(D(q, grow(chest, .8)), .5) for q in strips], U(chest, head),
             D(legs, grow(body, 1), grow(ends, .8)), D(ends, grow(body, 1.4)))
    return [(tr(p, .95), *c) for p, *c in front], tr(mono, .95)


# ---- the two languages
def num(v, digits=2):
    s = f"{v:.{digits}f}".rstrip("0").rstrip("."); return "0" if s in ("-0", "") else s
def d(p):
    pen = SVGPathPen(None, ntos=num); p.draw(pen); return pen.getCommands()


class One(BasePen):
    """Hands every curve on by itself: a font's quadratic may stand for several."""
    def __init__(self, to): super().__init__(None); self.to = to
    def _moveTo(self, a): self.to.moveTo(a)
    def _lineTo(self, a): self.to.lineTo(a)
    def _qCurveToOne(self, a, b): self.to.qCurveTo(a, b)
    def _curveToOne(self, a, b, c): self.to.curveTo(a, b, c)
    def _closePath(self): self.to.closePath()


def short(p, digits):
    """The same path in relative coordinates, a third smaller. Each point is rounded before the difference, so none drifts."""
    k = 10 ** digits; o, at, start = "", (0, 0), (0, 0)
    pen = RecordingPen(); p.draw(One(pen))
    for verb, points in pen.value:
        if verb in ("closePath", "endPath"): o += "z"; at = start; continue
        points = [(round(x * k), round(y * k)) for x, y in points]
        n = [num((v - w) / k, digits) for q in points for v, w in zip(q, at)]
        o += {"moveTo": "m", "lineTo": "l", "qCurveTo": "q", "curveTo": "c"}[verb]
        o += "".join(("" if i == 0 or x[0] == "-" else " ") + x for i, x in enumerate(n))
        at = points[-1]
        if verb == "moveTo": start = at
    return o


def svg(layers, box="14 14 80 80", clip=True):
    defs, o = "", ""
    for i, (p, c, *a) in enumerate(layers):
        if isinstance(c, dict):
            defs += (f'<linearGradient id="g{i}" gradientUnits="userSpaceOnUse" x1="{c["a"][0]}" y1="{c["a"][1]}" x2="{c["b"][0]}" y2="{c["b"][1]}">'
                     + "".join(f'<stop offset="{x}" stop-color="{y}"/>' for x, y in c["s"]) + "</linearGradient>")
            c = f"url(#g{i})"
        o += f'<path fill="{c}"' + (f' fill-opacity="{a[0]:.3g}"' if a else "") + f' d="{d(p)}"/>'
    if clip:
        defs += '<clipPath id="c"><rect x="14" y="14" width="80" height="80" rx="18"/></clipPath>'
        o = f'<g clip-path="url(#c)">{o}</g>'
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{box}" width="160" height="160"><defs>{defs}</defs>{o}</svg>\n'


ANDROID = 'xmlns:android="http://schemas.android.com/apk/res/android"'
def vector(layers):
    o = (f'<vector {ANDROID} xmlns:aapt="http://schemas.android.com/aapt"\n    android:width="108dp" android:height="108dp" '
         'android:viewportWidth="108" android:viewportHeight="108">\n')
    for p, c, *a in layers:
        alpha = f' android:fillAlpha="{a[0]:.3g}"' if a else ""
        path = short(p, 1 if a else 2)  # a tenth of a unit is a quarter of a pixel in a launcher: too fine for a faint layer
        if isinstance(c, str):
            o += f'<path android:fillColor="{c}"{alpha} android:pathData="{path}" />\n'; continue
        o += (f'<path{alpha} android:pathData="{path}"><aapt:attr name="android:fillColor">\n    <gradient android:type="linear" '
              f'android:startX="{c["a"][0]}" android:startY="{c["a"][1]}" android:endX="{c["b"][0]}" android:endY="{c["b"][1]}">'
              + "".join(f'<item android:offset="{x}" android:color="{y}" />' for x, y in c["s"]) + "</gradient>\n</aapt:attr></path>\n")
    return MADE + o + "</vector>\n"


MADE = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by docs/images/icon.py. -->\n'
# How many copies make a soft shadow. A launcher draws the icon at some 200 pixels, where more than these cannot be seen
# and weigh in the APK; the README's picture may be looked at larger.
IN_THE_APP, IN_THE_README = 11, 15
BACK = [(P("M0 0H108V108H0Z"), G("#54c8b8", "#136a7c", (26, 22), (82, 86)))]

if __name__ == "__main__":
    repo = pathlib.Path(sys.argv[1] if len(sys.argv) > 1 else pathlib.Path(__file__).parents[2])
    (repo / "docs/images/icon.svg").write_text(svg(BACK + bug(IN_THE_README)[0]))
    # A launcher may cut a circle of 36 around the centre, and the loose strip on the right would reach 38: in the app the
    # bug is a little smaller and to the left.
    front, mono = bug(IN_THE_APP)
    inside = lambda p: tr(p, .93, dx=-1.4)
    front, mono = [(inside(p), *c) for p, *c in front], inside(mono)
    res = repo / "app/res"
    for f in ("drawable", "mipmap-anydpi"): (res / f).mkdir(parents=True, exist_ok=True)
    for name, layers in (("background", BACK), ("foreground", front), ("monochrome", [(mono, "#ffffff")])):
        (res / f"drawable/ic_launcher_{name}.xml").write_text(vector(layers))
    (res / "mipmap-anydpi/ic_launcher.xml").write_text(MADE + f"<adaptive-icon {ANDROID}>\n" + "".join(
        f'    <{t} android:drawable="@drawable/ic_launcher_{t}" />\n' for t in ("background", "foreground", "monochrome")) + "</adaptive-icon>\n")
