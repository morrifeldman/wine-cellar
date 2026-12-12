#!/usr/bin/env python3
"""Generate the Sentinel carrier board layout from the schematic's netlist.

Writes, next to this script:
  sentinel.kicad_pcb       the board
  sentinel.kicad_dru       custom design rules (fab limits + the U1/U2 overlap exemption)
  sentinel.kicad_pro       board design settings and net classes (merged in)
  routing/sentinel.dsn     Specctra export the routing below was made from
  routing/sentinel.ses     Freerouting's result, imported into the board

Run with the system python3, which can import pcbnew (KiCad 9):
  python3 gen_pcb.py            place, import routing/sentinel.ses, pour, stitch
  python3 gen_pcb.py --route    also rerun Freerouting first (needs Java 25 and the jar;
                                see README)
  python3 gen_pcb.py --no-route place and pour only, for trying out placement

Placement is in board coordinates: millimetres from the board's top-left
corner, y pointing down, as seen from the top.
"""

import argparse
import hashlib
import json
import math
import os
import re
import shlex
import subprocess
import sys
import tempfile
from pathlib import Path

import pcbnew

HERE = Path(__file__).resolve().parent
sys.dont_write_bytecode = True  # importing gen_schematic must not litter the project
sys.path.insert(0, str(HERE))
from gen_schematic import parse  # noqa: E402  (shared S-expression reader)

PROJECT = "sentinel"
PCB = HERE / f"{PROJECT}.kicad_pcb"
SCH = HERE / f"{PROJECT}.kicad_sch"
PRO = HERE / f"{PROJECT}.kicad_pro"
ROUTING = HERE / "routing"
FOOTPRINTS = {"sentinel": HERE / "sentinel.pretty"}
KICAD_FOOTPRINTS = Path("/usr/share/kicad/footprints")

G = 2.54
ORIGIN = (30.0, 30.0)  # where the board's top-left corner sits on the KiCad page
W, H = 97.0, 63.0
# The top edge sits above y = 0 so the devkit's antenna stays inside the board
# outline, over the notch.
TOP = -5.5
CORNER_R = 3.0

SILK_W = 0.15
TEXT = 1.0
TEXT_W = 0.15


def mm(v):
    return pcbnew.FromMM(v)


def pt(x, y):
    return pcbnew.VECTOR2I(mm(ORIGIN[0] + x), mm(ORIGIN[1] + y))


def unpt(v):
    return (pcbnew.ToMM(v.x) - ORIGIN[0], pcbnew.ToMM(v.y) - ORIGIN[1])


# ---------------------------------------------------------------- placement
#
# Devkits: U1 pad 1 at (DEV_X, DEV_Y); U2 one pitch to the right, so that no
# holes coincide. Both antenna ends point up: the antenna takes the last ~6 mm
# of the devkit past pad 1 and sits over a notch in the top edge, so there is
# no board or copper under it but the board still frames it. The USB ends
# point down, into open board with nothing tall in front.
DEV_X, DEV_Y = 17.0, 2.0
U2_DX = G
# As wide as the header pads allow, so the module's antenna is over air end to end.
NOTCH = (21.0, 41.0, DEV_Y + 3.5)  # x from, x to, y of the notch floor

# Breakouts solder by their own pins. Each body is drawn from caliper
# measurements: `along` the pin row (pins centred), `depth` away from it, with
# the pin centres PIN_INSET in from the body edge. `pin1` is pad 1, `row` the
# direction pads count in, `body` the direction the body extends.
PIN_INSET = 1.3
BREAKOUTS = {
    # Top-left of the right half; the display reads upright with its pins on top.
    "J2": dict(name="SSD1306 OLED", along=27.4, depth=27.9, pin1=(62.0 - 1.5 * G, 3.0),
               row=(1, 0), body=(0, 1)),
    # Light sensors along the right edge, away from the raised devkit. Seen
    # from above with the sensor up, both number their pins right to left.
    "J4": dict(name="OPT3001", along=17.1, depth=18.8, pin1=(87.4 + 2.5 * G, 11.0),
               row=(-1, 0), body=(0, 1), note="sensor face up"),
    "J3": dict(name="VEML7700", along=16.6, depth=16.7, pin1=(87.4 + 2 * G, 32.0),
               row=(-1, 0), body=(0, 1), note="sensor face up"),
    # Bottom edge, as far from the ESP32 module and its regulator as fits.
    "J1": dict(name="BME280", along=15.3, depth=11.4, pin1=(70.0 - 2.5 * G, 51.0),
               row=(1, 0), body=(0, 1)),
}
PIN_NAMES = {}  # filled from the netlist: ref -> {pad number: pin function}

# DS18B20 probe pads: a column of three per probe, cable entering from the
# left edge between a pair of zip-tie slots.
DS_PAD_X = 10.0
DS_CENTRES = {"J5": 15.5, "J6": 27.5, "J7": 39.5}
ZIP_SLOT = dict(x=4.25, dy=2.5, length=3.5, width=1.5)

OTHERS = {
    # ref: (pad 1 xy, row direction of pad 2)
    "R1": ((12.0, 46.5), (0, 1)),
    "R2": ((49.0, 34.0), (1, 0)),
    "R3": ((49.0, 38.5), (1, 0)),
    "C1": ((50.0, 43.5), (1, 0)),
}
HOLES = {"H1": (5.0, TOP + 5.0), "H2": (W - 5.0, TOP + 5.0), "H3": (5.0, H - 5.0), "H4": (W - 5.0, H - 5.0)}

# BME280 thermal slot: an L along the body's left side, turning over its
# top-left corner; the rest of the top stays open for its six traces.
BME_SLOT_W = 1.2

# ---------------------------------------------------------------- netlist


def read_netlist():
    with tempfile.TemporaryDirectory() as tmp:
        out = Path(tmp) / "sentinel.net"
        subprocess.run(["kicad-cli", "sch", "export", "netlist", "-o", str(out), str(SCH)],
                       check=True, capture_output=True)
        tree = parse(out.read_text())

    def child(node, key):
        return next((c for c in node if isinstance(c, list) and c and c[0] == key), None)

    comps, nets = {}, {}
    for comp in child(tree, "components")[1:]:
        ref = str(child(comp, "ref")[1])
        props = {str(child(p, "name")[1]) for p in comp if isinstance(p, list) and p[0] == "property"}
        comps[ref] = dict(value=str(child(comp, "value")[1]),
                          footprint=str(child(comp, "footprint")[1]),
                          tstamp=str(child(comp, "tstamps")[1]),
                          dnp="dnp" in props, exclude_from_bom="exclude_from_bom" in props)
    for net in child(tree, "nets")[1:]:
        name = str(child(net, "name")[1])
        for node in net:
            if isinstance(node, list) and node[0] == "node":
                ref, pin = str(child(node, "ref")[1]), str(child(node, "pin")[1])
                func = child(node, "pinfunction")
                ptype = child(node, "pintype")
                nets[(ref, pin)] = (name, str(func[1]) if func else "", str(ptype[1]) if ptype else "")
    return comps, nets


# ---------------------------------------------------------------- project and rules

RULES = {
    "min_clearance": 0.2,
    "min_track_width": 0.2,
    "min_via_diameter": 0.6,
    "min_through_hole_diameter": 0.3,
    "min_via_annular_width": 0.15,
    "min_copper_edge_clearance": 0.5,
    "min_hole_clearance": 0.25,
    "min_hole_to_hole": 0.5,
    "min_text_height": 1.0,
    "min_text_thickness": 0.15,
    "min_silk_clearance": 0.0,
}

DRU = """(version 1)
# Fab limits for JLCPCB / PCBWay standard 2-layer boards. Board Setup holds the
# same numbers; repeating them here keeps them with the board if settings reset.
(rule "Copper clearance" (constraint clearance (min 0.2mm)))
(rule "Track width" (constraint track_width (min 0.2mm)))
(rule "Via size"
  (condition "A.Type == 'Via'")
  (constraint via_diameter (min 0.6mm))
  (constraint hole_size (min 0.3mm)))
(rule "Copper and holes to board edge" (constraint edge_clearance (min 0.5mm)))
(rule "Hole to hole" (constraint hole_to_hole (min 0.5mm)))
(rule "Silkscreen text"
  (layer "?.Silkscreen")
  (constraint text_height (min 1mm))
  (constraint text_thickness (min 0.15mm)))

# U1 (30-pin) and U2 (38-pin) are alternative sockets for one devkit: only one
# gets headers, so their courtyards overlap on purpose. This exempts exactly
# that pair from the courtyard check; every other footprint is still checked.
(rule "Alternative devkit footprints U1/U2 may overlap"
  (condition "(A.Reference == 'U1' && B.Reference == 'U2') || (A.Reference == 'U2' && B.Reference == 'U1')")
  (constraint courtyard_clearance (min -100mm)))
"""


def write_project():
    data = json.loads(PRO.read_text())
    board = data.setdefault("board", {})
    ds = board.setdefault("design_settings", {})
    ds.setdefault("rules", {}).update(RULES)
    ds["track_widths"] = [0.0, 0.3, 0.5]
    ds["via_dimensions"] = [{"diameter": 0.0, "drill": 0.0}, {"diameter": 0.6, "drill": 0.3}]
    base = dict(bus_width=12, clearance=0.2, diff_pair_gap=0.25, diff_pair_via_gap=0.25,
                diff_pair_width=0.2, line_style=0, microvia_diameter=0.3, microvia_drill=0.1,
                pcb_color="rgba(0, 0, 0, 0.000)", schematic_color="rgba(0, 0, 0, 0.000)",
                via_diameter=0.6, via_drill=0.3, wire_width=6)
    data["net_settings"] = {
        "classes": [dict(base, name="Default", priority=2147483647, track_width=0.3),
                    dict(base, name="Power", priority=0, track_width=0.5)],
        "meta": {"version": 4},
        "net_colors": None,
        "netclass_assignments": None,
        "netclass_patterns": [{"netclass": "Power", "pattern": "+3V3"},
                              {"netclass": "Power", "pattern": "GND"}],
    }
    data["boards"] = []
    PRO.write_text(json.dumps(data, indent=2) + "\n")
    (HERE / f"{PROJECT}.kicad_dru").write_text(DRU)


# ---------------------------------------------------------------- geometry helpers

def norm(v):
    length = math.hypot(*v)
    return (v[0] / length, v[1] / length)


def rounded_outline(points, radii):
    """Closed outline through `points` with a fillet of radii[i] at each corner.
    Returns segments: ("line", a, b) or ("arc", start, mid, end)."""
    n = len(points)
    corners = []
    for i in range(n):
        p, a, b = points[i], points[i - 1], points[(i + 1) % n]
        r = radii[i]
        if r == 0:
            corners.append((p, p, None))
            continue
        u, v = norm((a[0] - p[0], a[1] - p[1])), norm((b[0] - p[0], b[1] - p[1]))
        half = math.acos(max(-1, min(1, u[0] * v[0] + u[1] * v[1]))) / 2
        t = r / math.tan(half)
        t1 = (p[0] + u[0] * t, p[1] + u[1] * t)
        t2 = (p[0] + v[0] * t, p[1] + v[1] * t)
        bis = norm((u[0] + v[0], u[1] + v[1]))
        c = (p[0] + bis[0] * r / math.sin(half), p[1] + bis[1] * r / math.sin(half))
        m = norm((p[0] - c[0], p[1] - c[1]))
        corners.append((t1, t2, (c[0] + m[0] * r, c[1] + m[1] * r)))
    segs = []
    for i in range(n):
        t1, t2, mid = corners[i]
        if mid:
            segs.append(("arc", t1, mid, t2))
        nxt = corners[(i + 1) % n][0]
        if math.dist(t2, nxt) > 1e-3:
            segs.append(("line", t2, nxt))
    return segs


def rect_pts(x0, y0, x1, y1):
    return [(x0, y0), (x1, y0), (x1, y1), (x0, y1)]


def slot_outline(cx, cy, length, width, horizontal):
    hl, hw = (length / 2, width / 2) if horizontal else (width / 2, length / 2)
    return rounded_outline(rect_pts(cx - hl, cy - hw, cx + hl, cy + hw), [width / 2] * 4)


def clip_segment(a, b, circles, boxes=()):
    """Parts of segment a-b outside every circle (cx, cy, r) and box (x0, y0, x1, y1)."""
    spans = [(0.0, 1.0)]
    d = (b[0] - a[0], b[1] - a[1])
    dd = d[0] ** 2 + d[1] ** 2
    cuts = []
    for cx, cy, r in circles:
        f = (a[0] - cx, a[1] - cy)
        bq = 2 * (f[0] * d[0] + f[1] * d[1])
        cq = f[0] ** 2 + f[1] ** 2 - r * r
        disc = bq * bq - 4 * dd * cq
        if disc > 0:
            s = math.sqrt(disc)
            cuts.append(((-bq - s) / (2 * dd), (-bq + s) / (2 * dd)))
    for x0, y0, x1, y1 in boxes:
        t0, t1 = -1e9, 1e9
        for p0, dp, lo, hi in ((a[0], d[0], x0, x1), (a[1], d[1], y0, y1)):
            if abs(dp) < 1e-12:
                if not lo < p0 < hi:
                    t0, t1 = 1, 0
                continue
            u0, u1 = sorted(((lo - p0) / dp, (hi - p0) / dp))
            t0, t1 = max(t0, u0), min(t1, u1)
        if t0 < t1:
            cuts.append((t0, t1))
    for t0, t1 in cuts:
        out = []
        for lo, hi in spans:
            if t1 <= lo or t0 >= hi:
                out.append((lo, hi))
                continue
            if t0 > lo:
                out.append((lo, t0))
            if t1 < hi:
                out.append((t1, hi))
        spans = out
    return [((a[0] + d[0] * lo, a[1] + d[1] * lo), (a[0] + d[0] * hi, a[1] + d[1] * hi))
            for lo, hi in spans if (hi - lo) * math.sqrt(dd) > 0.3]


# ---------------------------------------------------------------- board builder

class Builder:
    def __init__(self, comps, nets):
        if PCB.exists():
            PCB.unlink()
        self.board = pcbnew.NewBoard(str(PCB))
        self.comps, self.nets = comps, nets
        self.fps = {}
        self.netinfo = {}
        self.keepclear = []  # (label, x0, y0, x1, y1): areas nothing else may overlap
        self.pad_circles = []
        self.silk_boxes = []  # footprint silkscreen our own drawing must not cross

    # -- primitives
    def shape(self, layer, kind, *pts_, width=SILK_W):
        s = pcbnew.PCB_SHAPE(self.board)
        if kind == "line":
            s.SetShape(pcbnew.SHAPE_T_SEGMENT)
            s.SetStart(pt(*pts_[0]))
            s.SetEnd(pt(*pts_[1]))
        elif kind == "arc":
            s.SetShape(pcbnew.SHAPE_T_ARC)
            s.SetArcGeometry(pt(*pts_[0]), pt(*pts_[1]), pt(*pts_[2]))
        elif kind == "circle":
            s.SetShape(pcbnew.SHAPE_T_CIRCLE)
            s.SetCenter(pt(*pts_[0]))
            s.SetEnd(pt(pts_[0][0] + pts_[1], pts_[0][1]))
        s.SetLayer(layer)
        s.SetWidth(mm(width))
        self.board.Add(s)
        return s

    def outline(self, segs, layer=pcbnew.Edge_Cuts, width=0.1):
        for seg in segs:
            self.shape(layer, seg[0], *seg[1:], width=width)

    def text(self, s, at, size=TEXT, angle=0, justify="center", layer=pcbnew.F_SilkS, bold=False):
        t = pcbnew.PCB_TEXT(self.board)
        t.SetText(s)
        t.SetLayer(layer)
        t.SetTextSize(pcbnew.VECTOR2I(mm(size), mm(size)))
        t.SetTextThickness(mm(max(TEXT_W, size * 0.15 if bold else TEXT_W)))
        t.SetTextAngleDegrees(angle)
        t.SetHorizJustify({"left": pcbnew.GR_TEXT_H_ALIGN_LEFT, "center": pcbnew.GR_TEXT_H_ALIGN_CENTER,
                           "right": pcbnew.GR_TEXT_H_ALIGN_RIGHT}[justify])
        t.SetPosition(pt(*at))
        self.board.Add(t)
        return t

    def silk_lines(self, pts_list, closed=False, layer=pcbnew.F_SilkS, dashed=False):
        """Silk polyline, broken where it would cross a pad."""
        out = []
        pairs = list(zip(pts_list, pts_list[1:] + (pts_list[:1] if closed else [])))
        for a, b in pairs:
            for p, q in clip_segment(a, b, self.pad_circles, self.silk_boxes):
                if dashed:
                    length = math.dist(p, q)
                    n = max(1, int(length / 1.6))
                    for i in range(n):
                        t0, t1 = i / n, (i + 0.55) / n
                        out.append(self.shape(layer, "line", (p[0] + (q[0] - p[0]) * t0, p[1] + (q[1] - p[1]) * t0),
                                              (p[0] + (q[0] - p[0]) * t1, p[1] + (q[1] - p[1]) * t1)))
                else:
                    out.append(self.shape(layer, "line", p, q))
        return out

    def rule_area(self, pts_list, name, tracks=True, vias=True, pour=True):
        z = pcbnew.ZONE(self.board)
        z.SetIsRuleArea(True)
        z.SetZoneName(name)
        z.SetLayerSet(pcbnew.LSET.AllCuMask())
        z.SetDoNotAllowTracks(tracks)
        z.SetDoNotAllowVias(vias)
        z.SetDoNotAllowCopperPour(pour)
        z.SetDoNotAllowPads(False)
        z.SetDoNotAllowFootprints(False)
        poly = z.Outline()
        poly.NewOutline()
        for p in pts_list:
            poly.Append(pt(*p))
        self.board.Add(z)
        return z

    # -- footprints
    def net(self, name):
        if name not in self.netinfo:
            ni = pcbnew.NETINFO_ITEM(self.board, name)
            self.board.Add(ni)
            self.netinfo[name] = ni
        return self.netinfo[name]

    def footprint(self, ref):
        comp = self.comps[ref]
        lib, name = comp["footprint"].split(":")
        libdir = FOOTPRINTS.get(lib, KICAD_FOOTPRINTS / f"{lib}.pretty")
        fp = pcbnew.FootprintLoad(str(libdir), name)
        fp.SetFPID(pcbnew.LIB_ID(lib, name))
        fp.SetReference(ref)
        fp.SetValue(comp["value"])
        fp.SetPath(pcbnew.KIID_PATH(f"/{comp['tstamp']}"))
        fp.SetDNP(comp["dnp"])
        attrs = fp.GetAttributes() & ~pcbnew.FP_EXCLUDE_FROM_BOM
        fp.SetAttributes(attrs | (pcbnew.FP_EXCLUDE_FROM_BOM if comp["exclude_from_bom"] else 0))
        self.board.Add(fp)
        for pad in fp.Pads():
            hit = self.nets.get((ref, pad.GetNumber()))
            if hit:
                netname, func, ptype = hit
                pad.SetNet(self.net(netname))
                pad.SetPinFunction(func)
                pad.SetPinType(ptype)
        self.fps[ref] = fp
        return fp

    def place(self, ref, pad1, row=None, angle=None):
        """Put pad 1 at `pad1`, turned so pad 2 lies in direction `row`."""
        fp = self.footprint(ref)
        pads = sorted(fp.Pads(), key=lambda p: (len(p.GetNumber()), p.GetNumber()))
        if angle is None and row is not None:
            for a in (0, 90, 180, 270):
                fp.SetOrientationDegrees(a)
                p1, p2 = unpt(pads[0].GetPosition()), unpt(pads[1].GetPosition())
                if (p2[0] - p1[0]) * row[0] + (p2[1] - p1[1]) * row[1] > 0.9 * math.dist(p1, p2):
                    break
            else:
                raise ValueError(ref)
        else:
            fp.SetOrientationDegrees(angle or 0)
        p1 = unpt(pads[0].GetPosition()) if pads and pads[0].GetNumber() else unpt(fp.GetPosition())
        cur = unpt(fp.GetPosition())
        fp.SetPosition(pt(cur[0] + pad1[0] - p1[0], cur[1] + pad1[1] - p1[1]))
        for pad in fp.Pads():
            if pad.GetAttribute() == pcbnew.PAD_ATTRIB_NPTH:
                continue
            x, y = unpt(pad.GetPosition())
            r = math.hypot(pcbnew.ToMM(pad.GetSize().x), pcbnew.ToMM(pad.GetSize().y)) / 2
            self.pad_circles.append((x, y, min(r, 1.0) + 0.2))
        # Fab-layer text repeats what the silkscreen already says and lands on
        # top of it in the 1:1 printout.
        for item in [i for i in fp.GraphicalItems()
                     if i.GetLayer() == pcbnew.F_Fab and isinstance(i, pcbnew.PCB_TEXT)]:
            fp.Remove(item)
        for item in fp.GraphicalItems():
            if item.GetLayer() == pcbnew.F_SilkS and isinstance(item, pcbnew.PCB_SHAPE):
                bb = item.GetBoundingBox()
                (x0, y0), (x1, y1) = unpt(bb.GetOrigin()), unpt(bb.GetEnd())
                self.silk_boxes.append((x0 - 0.15, y0 - 0.15, x1 + 0.15, y1 + 0.15))
        return fp

    def pads_xy(self, ref):
        return {p.GetNumber(): unpt(p.GetPosition()) for p in self.fps[ref].Pads()}

    def set_ref(self, ref, at, angle=0, visible=True, size=TEXT):
        f = self.fps[ref].Reference()
        f.SetVisible(visible)
        f.SetTextAngleDegrees(angle)
        f.SetTextSize(pcbnew.VECTOR2I(mm(size), mm(size)))
        f.SetTextThickness(mm(TEXT_W))
        f.SetPosition(pt(*at))

    def group(self, name, items):
        g = pcbnew.PCB_GROUP(self.board)
        g.SetName(name)
        for it in items:
            g.AddItem(it)
        self.board.Add(g)


# ---------------------------------------------------------------- layout

def build_outline(b):
    nx0, nx1, nd = NOTCH
    points = [(0, TOP), (nx0, TOP), (nx0, nd), (nx1, nd), (nx1, TOP), (W, TOP), (W, H), (0, H)]
    radii = [CORNER_R, 0.5, 1.0, 1.0, 0.5, CORNER_R, CORNER_R, CORNER_R]
    b.outline(rounded_outline(points, radii))
    b.keepclear.append(("antenna notch", nx0, TOP, nx1, nd))


def edge_keepouts(b):
    """Freerouting only knows copper clearance, not the 0.5 mm edge rule, so
    fence the outline (and the notch) off for tracks and vias."""
    k = 0.85
    t = TOP - 1
    nx0, nx1, nd = NOTCH
    for name, r in (("top", (-1, t, W + 1, TOP + k)), ("bottom", (-1, H - k, W + 1, H + 1)),
                    ("left", (-1, t, k, H + 1)), ("right", (W - k, t, W + 1, H + 1)),
                    ("notch", (nx0 - k, t, nx1 + k, nd + k))):
        b.rule_area(rect_pts(*r), f"edge {name}", pour=False)


def place_devkits(b):
    b.place("U1", (DEV_X, DEV_Y), angle=0)
    b.place("U2", (DEV_X + U2_DX, DEV_Y), angle=0)
    cx1, cx2 = DEV_X + 12.7, DEV_X + U2_DX + 12.7
    b.set_ref("U1", (cx1 - 5.0, 39.5))
    b.set_ref("U2", (cx2 + 5.0, 39.5))

    # Outlines of both devkit PCBs; their top edges stop at the notch.
    u1 = (cx1 - 14.25, DEV_Y - 6.0, cx1 + 14.25, DEV_Y - 6.0 + 51.7)
    u2 = (cx2 - 14.0, DEV_Y - 6.18, cx2 + 14.0, DEV_Y + 18 * G + 2.5)
    nx0, nx1, nd = NOTCH
    for (x0, y0, x1, y1), dashed in ((u1, False), (u2, True)):
        b.silk_lines([(nx0 - 0.6, y0), (x0, y0), (x0, y1), (x1, y1), (x1, y0), (nx1 + 0.6, y0)],
                     dashed=dashed)
    # U1's USB-C receptacle sticks out 1.48 mm past its PCB.
    usb_tip = DEV_Y - 6.0 + 53.18
    b.silk_lines([(cx1 - 4.5, u1[3]), (cx1 - 4.5, usb_tip), (cx1 + 4.5, usb_tip), (cx1 + 4.5, u1[3])])
    below = (cx1 + cx2) / 2
    b.text("USB end: U1 USB-C", (below, u2[3] + 2.0))
    b.text("U2 micro-USB (dashed)", (below, u2[3] + 3.6))
    mid = (DEV_X + U2_DX + 1.3 + DEV_X + 25.4 - 1.3) / 2
    b.text("ANTENNA END", (mid, nd + 1.7))
    b.text("Fit sockets for", (mid, 16.0), size=1.2)
    b.text("ONE devkit:", (mid, 17.8), size=1.2)
    b.text("U1 (30-pin)", (mid, 20.6), size=1.2)
    b.text("or", (mid, 22.4), size=1.2)
    b.text("U2 (38-pin)", (mid, 24.2), size=1.2)
    b.text("1", (DEV_X - 2.6, DEV_Y + 0.5))
    # Copper-free strip just below the notch, under the antenna's feed end.
    b.rule_area(rect_pts(nx0 - 1.0, nd - 0.5, nx1, nd + 3.0), "ESP32 antenna")
    # The +3V3 track joining U1 and U2 fences U1's lower GND pad into a sliver
    # of bottom pour too narrow to stitch. The pad already reaches GND through
    # the top pour; joining the sliver solidly stops DRC calling it starved.
    b.fps["U1"].FindPadByNumber("29").SetLocalZoneConnection(pcbnew.ZONE_CONNECTION_FULL)


def place_breakouts(b):
    for ref, spec in BREAKOUTS.items():
        fp = b.place(ref, spec["pin1"], row=spec["row"])
        n_pins = len(fp.Pads())
        rx, ry = spec["row"]
        nx, ny = spec["body"]
        span = (n_pins - 1) * G
        cx = spec["pin1"][0] + rx * span / 2
        cy = spec["pin1"][1] + ry * span / 2
        half = spec["along"] / 2
        near, far = -PIN_INSET, spec["depth"] - PIN_INSET
        corners = [(cx + rx * s * half + nx * d, cy + ry * s * half + ny * d)
                   for s, d in ((-1, near), (1, near), (1, far), (-1, far))]
        xs, ys = [c[0] for c in corners], [c[1] for c in corners]
        bbox = (min(xs), min(ys), max(xs), max(ys))
        b.keepclear.append((f"{ref} {spec['name']} body", *bbox))
        items = [fp]
        for layer in (pcbnew.F_SilkS, pcbnew.F_Fab):
            items += b.silk_lines(corners, closed=True, layer=layer)
        # Body label in the middle of the body, pin names under each pad.
        label_y = cy + ny * (far / 2 + 1.5)
        items.append(b.text(f"{ref} {spec['name']}", (cx, label_y)))
        dims = f"{spec['along']} x {spec['depth']} mm"
        items.append(b.text(dims, (cx, label_y + 1.6)))
        if spec.get("note"):
            items.append(b.text(spec["note"], (cx, label_y + 3.2)))
        for num, (x, y) in b.pads_xy(ref).items():
            items.append(b.text(PIN_NAMES[ref][num], (x, y + 1.7), angle=90, justify="right"))
        b.set_ref(ref, (cx, label_y), visible=False)  # the body label already names it
        b.group(f"{ref} {spec['name']}", items)


def place_ds18b20(b):
    zs = ZIP_SLOT
    for ref, cy in DS_CENTRES.items():
        b.place(ref, (DS_PAD_X, cy - 4.2), row=(0, 1))
        items = [b.fps[ref]]
        for dy in (-zs["dy"], zs["dy"]):
            b.outline(slot_outline(zs["x"], cy + dy, zs["length"], zs["width"], horizontal=True))
            b.rule_area(rect_pts(zs["x"] - zs["length"] / 2 - 0.6, cy + dy - zs["width"] / 2 - 0.6,
                                 zs["x"] + zs["length"] / 2 + 0.6, cy + dy + zs["width"] / 2 + 0.6),
                        f"{ref} zip-tie slot", pour=False)
        for num, (x, y) in b.pads_xy(ref).items():
            items.append(b.text({"1": "GND", "2": "DQ", "3": "VDD"}[num], (x + 1.4, y), justify="left"))
        b.set_ref(ref, (zs["x"], cy), size=TEXT)
        b.group(f"{ref} DS18B20", items)
        b.keepclear.append((f"{ref} probe", 0, cy - 5.2, 15.0, cy + 5.2))
    b.text("DS18B20", (1.0, 9.6), justify="left")


def place_others(b):
    for ref, (pad1, row) in OTHERS.items():
        b.place(ref, pad1, row=row)
    p = b.pads_xy("R1")
    b.set_ref("R1", (p["1"][0], (p["1"][1] + p["2"][1]) / 2), angle=90)
    b.fps["R1"].Value().SetVisible(False)
    for ref in ("R2", "R3"):
        p = b.pads_xy(ref)
        b.set_ref(ref, (p["1"][0] + 5.08, p["1"][1]))
        b.text("DNP", (p["2"][0] + 2.2, p["2"][1]), justify="left")
    p = b.pads_xy("C1")
    b.set_ref("C1", (p["2"][0] + 4.3, p["2"][1]))
    b.text("I²C pull-ups", (46.5, 31.3), justify="left")
    for ref, xy in HOLES.items():
        b.place(ref, xy, angle=0)
        b.set_ref(ref, xy, visible=False)
        b.keepclear.append((ref, xy[0] - 3.5, xy[1] - 3.5, xy[0] + 3.5, xy[1] + 3.5))
        b.text("M3", (xy[0], xy[1] + (4.6 if xy[1] < H / 2 else -4.6)))
        # Copper-free under the screw head and standoff (5.5 mm M3 head + margin).
        circle = [(xy[0] + 3.2 * math.cos(a * math.pi / 16), xy[1] + 3.2 * math.sin(a * math.pi / 16))
                  for a in range(32)]
        b.rule_area(circle, f"{ref} screw head")


def place_bme_slot(b):
    spec = BREAKOUTS["J1"]
    bx0, by0, bx1, by1 = next(k[1:] for k in b.keepclear if k[0].startswith("J1"))
    w = BME_SLOT_W
    x = bx0 - 1.6  # slot centreline
    y = by0 - 2.4
    xr = bx0 + 3.0
    y_end = H - 2.2
    pts_ = [(x - w / 2, y - w / 2), (xr, y - w / 2), (xr, y + w / 2),
            (x + w / 2, y + w / 2), (x + w / 2, y_end), (x - w / 2, y_end)]
    radii = [w / 2, w / 2, w / 2, 0, w / 2, w / 2]
    b.outline(rounded_outline(pts_, radii))
    k = w / 2 + 0.6
    b.rule_area(rect_pts(x - k, y - k, x + k, y_end + k), "BME280 slot side", pour=False)
    b.rule_area(rect_pts(x - k, y - k, xr + k, y + k), "BME280 slot top", pour=False)
    # No copper under the sensor body: keeps the ground pour from carrying heat to it.
    pin_y = spec["pin1"][1]
    # It starts 2.4 mm below the pins, leaving room for one track along the row.
    b.rule_area(rect_pts(x + w / 2 + 0.5, pin_y + 2.4, bx1 + 0.8, by1 + 0.8), "BME280 no copper")


def place_title(b):
    cx = DEV_X + 12.7 + 1.3
    b.text("Wine Cellar Sentinel", (cx, 56.6), size=1.5, bold=True)
    b.text("rev A  2026-12", (cx, 59.0), size=1.2)


def check_keepclear(b):
    """Breakout bodies (and the other keep-clear areas) must not overlap each
    other: 1 mm slack around every body, so 2 mm between two bodies."""
    ok = True
    items = b.keepclear
    for i, (na, *ra) in enumerate(items):
        for nb, *rb in items[i + 1:]:
            pad_ = 1.0 if ("body" in na or "body" in nb) else 0.0
            if "body" in na and "body" in nb:
                pad_ = 2.0
            if (ra[0] < rb[2] + pad_ and rb[0] < ra[2] + pad_ and
                    ra[1] < rb[3] + pad_ and rb[1] < ra[3] + pad_):
                print(f"  overlap: {na} {ra} <-> {nb} {rb}")
                ok = False
    for n, x0, y0, x1, y1 in items:
        if "body" in n and (x0 < -0.01 or x1 > W + 0.01 or y0 < TOP - 0.01 or y1 > H + 0.01):
            print(f"  off board: {n}")
            ok = False
    # Every other footprint's courtyard must stay clear of the breakout bodies.
    for ref, fp in b.fps.items():
        if ref.startswith("U") or ref in BREAKOUTS:
            continue
        bb = fp.GetCourtyard(pcbnew.F_CrtYd).BBox()
        x0, y0 = unpt(bb.GetOrigin())
        x1, y1 = unpt(bb.GetEnd())
        for n, *r in items:
            if "body" in n and x0 < r[2] + 0.5 and r[0] < x1 + 0.5 and y0 < r[3] + 0.5 and r[1] < y1 + 0.5:
                print(f"  {ref} courtyard under {n}")
                ok = False
    return ok


# ---------------------------------------------------------------- routing

def track(b, net, pts_, layer, width):
    for a, c in zip(pts_, pts_[1:]):
        t = pcbnew.PCB_TRACK(b.board)
        t.SetStart(pt(*a))
        t.SetEnd(pt(*c))
        t.SetLayer(layer)
        t.SetWidth(mm(width))
        t.SetNet(b.net(net))
        b.board.Add(t)


def hand_route(b):
    """BME280 VCC (pin 1) to CSB (pin 5) runs just under the pin row, between
    the pads and the no-copper area; Freerouting does not find this gap."""
    p = b.pads_xy("J1")
    y = p["1"][1] + 1.6
    track(b, "+3V3", [p["1"], (p["1"][0], y), (p["5"][0], y), p["5"]], pcbnew.B_Cu, 0.5)


def sanitise_dsn(text):
    """Drop part-number fields: KiCad writes component values into them
    unescaped, and the OLED's value (0.96") ends the quoted string early,
    which makes Freerouting silently lose the next component."""
    return re.sub(r" \(PN .*\)\)$", ")", text, flags=re.M)


def dsn_digest(text):
    """Hash of a DSN export minus lines that name files or tools."""
    keep = [ln for ln in text.splitlines()
            if not ln.strip().startswith(("(pcb ", "(host_cad", "(host_version"))]
    return hashlib.sha256("\n".join(keep).encode()).hexdigest()


def route(board, rerun, passes):
    ROUTING.mkdir(exist_ok=True)
    dsn, ses = ROUTING / f"{PROJECT}.dsn", ROUTING / f"{PROJECT}.ses"
    with tempfile.TemporaryDirectory() as tmp:
        fresh = Path(tmp) / f"{PROJECT}.dsn"
        if not pcbnew.ExportSpecctraDSN(board, str(fresh)):
            sys.exit("DSN export failed")
        text = sanitise_dsn(fresh.read_text())
    if rerun:
        dsn.write_text(text)
        jar = os.environ.get("FREEROUTING_JAR")
        if not jar:
            sys.exit("set FREEROUTING_JAR to the freerouting-2.x.jar path")
        java = shlex.split(os.environ.get("JAVA", "java"))
        cmd = java + ["-jar", jar, "-de", str(dsn), "-do", str(ses), "-mp", str(passes),
                      "--gui.enabled=false"]
        print("  " + " ".join(shlex.quote(c) for c in cmd))
        subprocess.run(cmd, check=True)
    elif not dsn.exists() or dsn_digest(dsn.read_text()) != dsn_digest(text):
        sys.exit("placement differs from routing/sentinel.dsn: rerun with --route "
                 "(or --no-route to skip routing)")
    if not ses.exists() or not pcbnew.ImportSpecctraSES(board, str(ses)):
        sys.exit(f"could not import {ses}")


# ---------------------------------------------------------------- copper pour

def add_pours(b):
    gnd = b.net("GND")
    zones = []
    for layer in (pcbnew.F_Cu, pcbnew.B_Cu):
        z = pcbnew.ZONE(b.board)
        z.SetLayer(layer)
        z.SetNet(gnd)
        z.SetZoneName(f"GND {b.board.GetLayerName(layer)}")
        z.SetLocalClearance(mm(0.3))
        z.SetMinThickness(mm(0.25))
        z.SetThermalReliefGap(mm(0.4))
        z.SetThermalReliefSpokeWidth(mm(0.5))
        z.SetPadConnection(pcbnew.ZONE_CONNECTION_THERMAL)
        # Islands are kept for the first fill so stitching vias can reach
        # pour that tracks have fenced off; see main().
        z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_NEVER)
        poly = z.Outline()
        poly.NewOutline()
        for p in rect_pts(-1, TOP - 1, W + 1, H + 1):
            poly.Append(pt(*p))
        b.board.Add(z)
        zones.append(z)
    return zones


def fill(b):
    filler = pcbnew.ZONE_FILLER(b.board)
    filler.Fill(b.board.Zones())


def stitch(b, zones, pitch=5.0, via_d=0.6, drill=0.3, margin=0.45):
    """GND vias on a grid wherever both pours have room for one."""
    fills = [z.GetFilledPolysList(z.GetLayer()) for z in zones]
    r = via_d / 2 + margin
    ring = [(r * math.cos(a * math.pi / 4), r * math.sin(a * math.pi / 4)) for a in range(8)]
    holes = [(x, y) for x, y, _ in b.pad_circles]
    for ref in HOLES:
        holes.append(HOLES[ref])
    no_vias = [z.Outline() for z in b.board.Zones() if z.GetIsRuleArea() and z.GetDoNotAllowVias()]
    # A via drilled through silkscreen leaves a gap in the ink, and JLCPCB's DFM flags each one.
    silk = [d for d in b.board.GetDrawings() if d.GetLayer() == pcbnew.F_SilkS]
    for fp in b.board.GetFootprints():
        silk += [d for d in [fp.Reference(), *fp.GraphicalItems()] if d.GetLayer() == pcbnew.F_SilkS]
    added = 0
    y = TOP + pitch / 2 + 1.0
    while y < H:
        x = pitch / 2 + 1.0
        while x < W:
            inside = all(f.Contains(pt(x + dx, y + dy)) for f in fills for dx, dy in [(0, 0)] + ring)
            far_from_holes = all(math.dist((x, y), h) > 2.2 for h in holes)
            clear = (not any(o.Collide(pt(x, y), mm(via_d / 2 + 0.1)) for o in no_vias)
                     and not any(d.HitTest(pt(x, y), mm(via_d / 2 + 0.2)) for d in silk))
            if inside and far_from_holes and clear:
                v = pcbnew.PCB_VIA(b.board)
                v.SetPosition(pt(x, y))
                v.SetWidth(mm(via_d))
                v.SetDrill(mm(drill))
                v.SetNet(b.net("GND"))
                b.board.Add(v)
                added += 1
            x += pitch
        y += pitch
    return added


# ---------------------------------------------------------------- main

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--route", action="store_true", help="rerun Freerouting")
    ap.add_argument("--no-route", action="store_true", help="skip routing")
    ap.add_argument("--passes", type=int, default=40)
    args = ap.parse_args()

    # Seeded UUIDs keep reruns byte-identical, so board diffs show real changes.
    pcbnew.KIID.SeedGenerator(0x5E471E)
    comps, nets = read_netlist()
    for (ref, pin), (_, func, _) in nets.items():
        PIN_NAMES.setdefault(ref, {})[pin] = func
    write_project()
    b = Builder(comps, nets)
    build_outline(b)
    edge_keepouts(b)
    place_devkits(b)
    place_breakouts(b)
    place_ds18b20(b)
    place_others(b)
    place_bme_slot(b)
    place_title(b)
    if not check_keepclear(b):
        sys.exit("placement overlaps")
    placed = set(b.fps)
    missing = set(comps) - placed
    if missing:
        sys.exit(f"not placed: {sorted(missing)}")

    hand_route(b)
    if not args.no_route:
        route(b.board, args.route, args.passes)
    zones = add_pours(b)
    fill(b)
    vias = stitch(b, zones)
    for z in zones:
        z.SetIslandRemovalMode(pcbnew.ISLAND_REMOVAL_MODE_ALWAYS)
    fill(b)
    pcbnew.SaveBoard(str(PCB), b.board)
    print(f"Wrote {PCB.name}: {W:g} x {H - TOP:g} mm, {len(b.fps)} footprints, "
          f"{len(b.board.GetTracks())} tracks/vias ({vias} stitching vias)")


if __name__ == "__main__":
    main()
