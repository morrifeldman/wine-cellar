#!/usr/bin/env python3
"""Generate the Sentinel carrier board schematic and its project-local libraries.

Writes, next to this script:
  sentinel.kicad_pro, sym-lib-table, fp-lib-table
  sentinel.kicad_sym          devkit + breakout symbols
  sentinel.pretty/*.kicad_mod devkit footprints
  sentinel.kicad_sch          the schematic sheet

Run with the system python3 (no third-party deps). Output is deterministic:
UUIDs are derived from stable keys, so reruns produce byte-identical files.
Afterwards every footprint reference is loaded through pcbnew, when available,
to prove it resolves.
"""

import json
import math
import sys
import uuid
from pathlib import Path

HERE = Path(__file__).resolve().parent
KICAD_SYMBOLS = Path("/usr/share/kicad/symbols")
KICAD_FOOTPRINTS = Path("/usr/share/kicad/footprints")
PROJECT = "sentinel"
LIB = "sentinel"
G = 2.54
NS = uuid.UUID("6f1c2a52-5a0e-4c47-9d8e-2b1f0c3e7a10")


def uid(key):
    return str(uuid.uuid5(NS, key))


# ---------------------------------------------------------------- S-expressions

class Q(str):
    """A quoted string atom."""


def fmt_num(v):
    s = f"{round(v, 4):.4f}".rstrip("0").rstrip(".")
    return "0" if s in ("-0", "") else s


def atom(a):
    if isinstance(a, Q):
        return '"' + a.replace("\\", "\\\\").replace('"', '\\"').replace("\n", "\\n") + '"'
    if isinstance(a, bool):
        return "yes" if a else "no"
    if isinstance(a, (int, float)):
        return fmt_num(a)
    return str(a)


def dump(node, indent=0):
    if not isinstance(node, list):
        return atom(node)
    if all(not isinstance(c, list) for c in node):
        return "(" + " ".join(atom(c) for c in node) + ")"
    tabs = "\t" * (indent + 1)
    parts = [atom(c) for c in node if not isinstance(c, list)]
    head = "(" + " ".join(parts)
    body = "".join("\n" + tabs + dump(c, indent + 1) for c in node if isinstance(c, list))
    # Keep (xy ..) runs on one line, as KiCad does, by not special-casing them;
    # readability is fine either way and the parser does not care.
    return head + body + "\n" + "\t" * indent + ")"


def parse(text):
    tokens, i, n = [], 0, len(text)
    while i < n:
        c = text[i]
        if c in "()":
            tokens.append(c)
            i += 1
        elif c.isspace():
            i += 1
        elif c == '"':
            j, buf = i + 1, []
            while text[j] != '"':
                if text[j] == "\\":
                    j += 1
                    buf.append({"n": "\n"}.get(text[j], text[j]))
                else:
                    buf.append(text[j])
                j += 1
            tokens.append(Q("".join(buf)))
            i = j + 1
        else:
            j = i
            while j < n and not text[j].isspace() and text[j] not in '()"':
                j += 1
            tokens.append(text[i:j])
            i = j
    stack = [[]]
    for t in tokens:
        if t == "(":
            stack.append([])
        elif t == ")":
            done = stack.pop()
            stack[-1].append(done)
        else:
            stack[-1].append(t)
    return stack[0][0]


def font(size=1.27, *extra):
    return ["effects", ["font", ["size", size, size], *extra]]


def effects(size=1.27, justify=None, hide=False, bold=False):
    f = ["font", ["size", size, size]]
    if bold:
        f.append(["bold", "yes"])
    e = ["effects", f]
    if justify:
        e.append(["justify", *justify.split()])
    if hide:
        e.append(["hide", "yes"])
    return e


# ---------------------------------------------------------------- stock symbols

_stock_cache = {}


def stock_symbol(lib, name):
    """Return (lib_symbols entry renamed to lib:name, {pin number: (x, y)})."""
    if lib not in _stock_cache:
        _stock_cache[lib] = parse((KICAD_SYMBOLS / f"{lib}.kicad_sym").read_text())
    for node in _stock_cache[lib]:
        if isinstance(node, list) and node[:2] == ["symbol", name]:
            sym = [node[0], Q(f"{lib}:{name}")] + node[2:]
            return sym, collect_pins(sym)
    raise KeyError(f"{lib}:{name}")


def collect_pins(sym):
    pins = {}

    def walk(n):
        if not isinstance(n, list):
            return
        if n and n[0] == "pin":
            at = next(c for c in n if isinstance(c, list) and c[0] == "at")
            num = next(c for c in n if isinstance(c, list) and c[0] == "number")
            name = next(c for c in n if isinstance(c, list) and c[0] == "name")
            pins[str(num[1])] = (float(at[1]), float(at[2]), str(name[1]))
            return
        for c in n:
            walk(c)

    walk(sym)
    return pins


# ---------------------------------------------------------------- custom symbols

def box_symbol(name, ref, value, footprint, description, left, right=(), width=20.32):
    """Rectangular symbol; left pins numbered first, top to bottom, then right.

    Pins are (name, electrical_type). Pin order follows the physical header
    order, so the symbol reads like the board it stands for.
    """
    rows = max(len(left), len(right))
    top = math.ceil((rows - 1) / 2) * G
    half = width / 2
    pins, pin_nodes = {}, []
    number = 1
    for side, plist in ((-1, left), (1, right)):
        for i, (pname, ptype) in enumerate(plist):
            x, y = side * (half + G), top - i * G
            pins[str(number)] = (x, y, pname)
            pin_nodes.append(
                ["pin", ptype, "line", ["at", x, y, 0 if side < 0 else 180], ["length", G],
                 ["name", Q(pname), effects()], ["number", Q(str(number)), effects()]])
            number += 1
    body_top, body_bottom = top + G, top - rows * G
    sym = ["symbol", Q(name),
           ["pin_names", ["offset", 1.016]],
           ["exclude_from_sim", "no"], ["in_bom", "yes"], ["on_board", "yes"],
           ["property", Q("Reference"), Q(ref), ["at", 0, body_top + 1.27, 0], effects()],
           ["property", Q("Value"), Q(value), ["at", 0, body_bottom - 1.27, 0], effects()],
           ["property", Q("Footprint"), Q(footprint), ["at", 0, 0, 0], effects(hide=True)],
           ["property", Q("Datasheet"), Q("~"), ["at", 0, 0, 0], effects(hide=True)],
           ["property", Q("Description"), Q(description), ["at", 0, 0, 0], effects(hide=True)],
           ["symbol", Q(f"{name}_0_1"),
            ["rectangle", ["start", -half, body_top], ["end", half, body_bottom],
             ["stroke", ["width", 0.254], ["type", "default"]], ["fill", ["type", "background"]]]],
           ["symbol", Q(f"{name}_1_1"), *pin_nodes],
           ["embedded_fonts", "no"]]
    return sym, pins, (body_top, body_bottom)


def io(n):
    return (f"IO{n}", "bidirectional")


PWR = "power_in"
U1_LEFT = [("EN", "input"), ("VP(36)", "input"), ("VN(39)", "input"), io(34), io(35), io(32),
           io(33), io(25), io(26), io(27), io(14), io(12), io(13), ("GND", PWR), ("VIN", PWR)]
U1_RIGHT = [io(23), io(22), ("TX0", "bidirectional"), ("RX0", "bidirectional"), io(21), io(19),
            io(18), io(5), io(17), io(16), io(4), io(2), io(15), ("GND", PWR), ("3V3", PWR)]
U2_LEFT = [("3V3", PWR), ("EN", "input"), ("VP", "input"), ("VN", "input"), io(34), io(35),
           io(32), io(33), io(25), io(26), io(27), io(14), io(12), ("GND", PWR), io(13),
           ("SD2", "bidirectional"), ("SD3", "bidirectional"), ("CMD", "bidirectional"), ("5V", PWR)]
U2_RIGHT = [("GND", PWR), io(23), io(22), ("TX", "bidirectional"), ("RX", "bidirectional"), io(21),
            ("GND", PWR), io(19), io(18), io(5), io(17), io(16), io(4), io(0), io(2), io(15),
            ("SD1", "bidirectional"), ("SD0", "bidirectional"), ("CLK", "bidirectional")]

P = "passive"
CUSTOM = {
    "ESP32_DevKit_30pin": dict(
        ref="U", value="ESP32 DevKit 30-pin", footprint=f"{LIB}:ESP32_DevKit_30pin",
        description="ESP32 DOIT-style devkit, 2x15, 25.4 mm row spacing (USB-C, CH340C)",
        left=U1_LEFT, right=U1_RIGHT),
    "ESP32_DevKit_38pin": dict(
        ref="U", value="ESP32 DevKitC 38-pin", footprint=f"{LIB}:ESP32_DevKit_38pin",
        description="ESP32-DevKitC-style devkit, 2x19, 25.4 mm row spacing (micro-USB, CP2102)",
        left=U2_LEFT, right=U2_RIGHT),
    "BME280_Breakout": dict(
        ref="J", value="BME280", width=12.7,
        footprint="Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical",
        description="Purple 6-pin BME280 breakout socket",
        left=[("VCC", P), ("GND", P), ("SCL", P), ("SDA", P), ("CSB", P), ("SDO", P)]),
    "SSD1306_Breakout": dict(
        ref="J", value="SSD1306 OLED 0.96\"", width=12.7,
        footprint="Connector_PinHeader_2.54mm:PinHeader_1x04_P2.54mm_Vertical",
        description="0.96 inch SSD1306 I2C OLED, soldered directly by its own pins",
        left=[("GND", P), ("VCC", P), ("SCL", P), ("SDA", P)]),
    "VEML7700_Breakout": dict(
        ref="J", value="VEML7700", width=12.7,
        footprint="Connector_PinHeader_2.54mm:PinHeader_1x05_P2.54mm_Vertical",
        description="Adafruit-style VEML7700 breakout socket",
        left=[("VIN", P), ("3Vo", P), ("GND", P), ("SCL", P), ("SDA", P)]),
    "OPT3001_Breakout": dict(
        ref="J", value="OPT3001 (CJMCU-3001)", width=12.7,
        footprint="Connector_PinHeader_2.54mm:PinHeader_1x06_P2.54mm_Vertical",
        description="CJMCU-3001 OPT3001 breakout socket",
        left=[("VCC", P), ("GND", P), ("SCL", P), ("SDA", P), ("INT", P), ("ADD", P)]),
    "DS18B20_Pads": dict(
        ref="J", value="DS18B20 probe", width=12.7,
        footprint="Connector_Wire:SolderWire-0.25sqmm_1x03_P4.2mm_D0.65mm_OD1.7mm",
        description="Solder pads for a DS18B20 probe cable",
        left=[("GND", P), ("DQ", P), ("VDD", P)]),
}


# ---------------------------------------------------------------- footprints

def devkit_footprint(name, rows, width, antenna, length, descr, usb_tip=None, marker_side=-1):
    """2xN socket footprint. Pad 1 is the top-left pin (antenna end up),
    pads 1..N run down the left row and N+1..2N down the right row, matching
    the symbol. The F.Fab/courtyard outline is the devkit PCB: `width` wide,
    starting `antenna` above the first pin row and `length` long; `usb_tip`
    is how far below the first pin row the USB connector reaches, if it sticks
    out past the PCB. The pin-1 tick sits outside the left row (marker_side
    -1) or inside it (+1): when two devkit footprints share the board offset
    by one pitch, an outside tick would land on the other footprint's pad."""
    span = (rows - 1) * G
    x0, x1 = 12.7 - width / 2, 12.7 + width / 2
    y0 = -antenna
    y1 = y0 + length
    crt_bottom = max(y1, usb_tip or y1)
    key = f"fp-{name}"
    n = [0]

    def u():
        n[0] += 1
        return ["uuid", Q(uid(f"{key}-{n[0]}"))]

    def line(a, b, layer, w):
        return ["fp_line", ["start", *a], ["end", *b],
                ["stroke", ["width", w], ["type", "solid"]], ["layer", Q(layer)], u()]

    def rect(a, b, layer, w):
        return ["fp_rect", ["start", *a], ["end", *b],
                ["stroke", ["width", w], ["type", "solid"]], ["fill", "no"], ["layer", Q(layer)], u()]

    def text(s, at, layer, size=1.0):
        return ["fp_text", "user", Q(s), ["at", *at, 0], ["layer", Q(layer)], u(),
                ["effects", ["font", ["size", size, size], ["thickness", 0.15]]]]

    items = [
        "footprint", Q(name), ["version", 20241229], ["generator", Q("sentinel_gen")],
        ["generator_version", Q("9.0")], ["layer", Q("F.Cu")], ["descr", Q(descr)],
        ["tags", Q("ESP32 devkit socket 2.54mm 25.4mm")],
        ["property", Q("Reference"), Q("REF**"), ["at", 12.7, y0 - 1.5, 0], ["layer", Q("F.SilkS")], u(),
         ["effects", ["font", ["size", 1, 1], ["thickness", 0.15]]]],
        ["property", Q("Value"), Q(name), ["at", 12.7, y1 + 1.5, 0], ["layer", Q("F.Fab")], u(),
         ["effects", ["font", ["size", 1, 1], ["thickness", 0.15]]]],
        ["attr", "through_hole"],
        rect((x0, y0), (x1, y1), "F.Fab", 0.1),
        text("ANTENNA", (12.7, y0 + 3), "F.Fab"),
        rect((x0 - 0.25, y0 - 0.25), (x1 + 0.25, crt_bottom + 0.25), "F.CrtYd", 0.05),
    ]
    if usb_tip and usb_tip > y1:
        items.append(rect((12.7 - 4.5, usb_tip - 7.3), (12.7 + 4.5, usb_tip), "F.Fab", 0.1))
        items.append(text("USB", (12.7, usb_tip - 3.6), "F.Fab"))
    # Row boxes narrower than one pitch, so two devkit footprints offset by a
    # pitch do not draw overlapping silkscreen.
    for col in (0, 25.4):
        items.append(rect((col - 1.15, -1.15), (col + 1.15, span + 1.15), "F.SilkS", 0.12))
    tick = -2.0 if marker_side < 0 else 2.0
    items.append(line((tick, -1.33), (tick, 1.33), "F.SilkS", 0.12))
    for c, col in enumerate((0, 25.4)):
        for i in range(rows):
            num = c * rows + i + 1
            shape = "rect" if num == 1 else "circle"
            items.append(["pad", Q(str(num)), "thru_hole", shape, ["at", col, i * G],
                          ["size", 1.7, 1.7], ["drill", 1.0], ["layers", Q("*.Cu"), Q("*.Mask")],
                          ["remove_unused_layers", "no"], u()])
    items.append(["embedded_fonts", "no"])
    return items


# ---------------------------------------------------------------- schematic model

class Schematic:
    def __init__(self):
        self.root = uid("root")
        self.lib_symbols = {}
        self.pins = {}
        self.items = []
        self.counter = 0
        self.pwr_n = 0
        self.flg_n = 0

    def key(self, kind):
        self.counter += 1
        return uid(f"{kind}-{self.counter}")

    def use(self, lib_id, sym, pins):
        if lib_id not in self.lib_symbols:
            self.lib_symbols[lib_id] = sym
            self.pins[lib_id] = pins

    # -- primitives
    def wire(self, a, b):
        self.items.append(["wire", ["pts", ["xy", *a], ["xy", *b]],
                           ["stroke", ["width", 0], ["type", "default"]], ["uuid", Q(self.key("wire"))]])

    def label(self, name, at, angle):
        just = "left bottom" if angle == 0 else "right bottom"
        self.items.append(["label", Q(name), ["at", *at, angle], effects(justify=just),
                           ["uuid", Q(self.key("label"))]])

    def no_connect(self, at):
        self.items.append(["no_connect", ["at", *at], ["uuid", Q(self.key("nc"))]])

    def text(self, s, at, size=1.27, bold=False):
        self.items.append(["text", Q(s), ["exclude_from_sim", "no"], ["at", *at, 0],
                           effects(size, "left top", bold=bold), ["uuid", Q(self.key("text"))]])

    def box(self, a, b):
        self.items.append(["rectangle", ["start", *a], ["end", *b],
                           ["stroke", ["width", 0], ["type", "dash"]], ["fill", ["type", "none"]],
                           ["uuid", Q(self.key("rect"))]])

    def symbol(self, lib_id, ref, value, at, angle=0, footprint="", fields=None, dnp=False,
               in_bom=True):
        """Place a symbol. `fields` maps Reference/Value to (x, y, justify) or
        None to hide; positions are absolute sheet coordinates."""
        x, y = at
        fields = fields or {}
        su = self.key(f"sym-{ref}")
        props = []
        for pname, pval in (("Reference", ref), ("Value", value)):
            spec = fields.get(pname, "hide")
            if spec == "hide":
                props.append(["property", Q(pname), Q(pval), ["at", x, y, 0], effects(hide=True)])
            else:
                fx, fy, just, *fangle = spec
                fa = fangle[0] if fangle else 0
                props.append(["property", Q(pname), Q(pval), ["at", fx, fy, fa], effects(justify=just)])
        for pname, pval in (("Footprint", footprint), ("Datasheet", "~"), ("Description", "")):
            props.append(["property", Q(pname), Q(pval), ["at", x, y, 0], effects(hide=True)])
        pin_nodes = [["pin", Q(num), ["uuid", Q(uid(f"{su}-pin-{num}"))]]
                     for num in sorted(self.pins[lib_id], key=lambda s: (len(s), s))]
        self.items.append(
            ["symbol", ["lib_id", Q(lib_id)], ["at", x, y, angle], ["unit", 1],
             ["exclude_from_sim", "no"], ["in_bom", in_bom], ["on_board", True], ["dnp", dnp],
             ["uuid", Q(su)], *props, *pin_nodes,
             ["instances", ["project", Q(PROJECT),
                            ["path", Q(f"/{self.root}"), ["reference", Q(ref)], ["unit", 1]]]]])
        return Placed(self, lib_id, at, angle)

    # -- power ports
    def power(self, net, at, direction):
        """Power port whose graphic points `direction`: up/down/left/right."""
        lib_id = {"+3V3": "power:+3V3", "GND": "power:GND"}[net]
        natural = "up" if net == "+3V3" else "down"
        angle = rotation_between(natural, direction)
        self.pwr_n += 1
        ref = f"#PWR{self.pwr_n:02d}"
        x, y = at
        if direction in ("left", "right"):
            # Centred text: KiCad mirrors justification with the symbol, and a
            # field's angle is stored relative to it, so 90 reads horizontally.
            s = 1 if direction == "right" else -1
            vpos = (x + s * (2.54 + 1.0 + len(net) * 0.6), y, "", 90)
        else:
            s = -1 if direction == "up" else 1
            vpos = (x, y + s * 4.0, "")
        self.symbol(lib_id, ref, net, at, angle, fields={"Value": vpos}, in_bom=False)

    def pwr_flag(self, at, direction):
        self.flg_n += 1
        x, y = at
        s = -1 if direction == "up" else 1
        self.symbol("power:PWR_FLAG", f"#FLG{self.flg_n:02d}", "PWR_FLAG", at,
                    rotation_between("up", direction),
                    fields={"Value": (x, y + s * 4.0, "")}, in_bom=False)

    def attach(self, pin_xy, side, net, label_stub=15.24):
        """Wire a stub outward from a pin end, then label or power port.

        Labels sit further out than power ports so that, on headers where
        power and signal pins alternate, label text clears the port text of
        the neighbouring rows. The devkits' signal pins are never next to a
        power pin, so they can take a shorter `label_stub`."""
        x, y = pin_xy
        stub = 5.08 if net in ("+3V3", "GND") else label_stub
        end = (x + side * stub, y)
        self.wire(pin_xy, end)
        if net in ("+3V3", "GND"):
            self.power(net, end, "right" if side > 0 else "left")
        else:
            self.label(net, end, 0 if side > 0 else 180)

    # -- output
    def write(self, path, title_block):
        doc = ["kicad_sch", ["version", 20250114], ["generator", Q("sentinel_gen")],
               ["generator_version", Q("9.0")], ["uuid", Q(self.root)], ["paper", Q("USLetter")],
               title_block,
               ["lib_symbols", *self.lib_symbols.values()],
               *self.items,
               ["sheet_instances", ["path", Q("/"), ["page", Q("1")]]],
               ["embedded_fonts", "no"]]
        Path(path).write_text(dump(doc) + "\n")


def rotation_between(natural, wanted):
    order = ["up", "left", "down", "right"]  # counter-clockwise steps of 90 degrees
    return ((order.index(wanted) - order.index(natural)) % 4) * 90


class Placed:
    def __init__(self, sch, lib_id, at, angle):
        self.sch, self.lib_id, self.at, self.angle = sch, lib_id, at, angle

    def pin(self, key):
        """Sheet coordinates of a pin, looked up by number or unique name."""
        pins = self.sch.pins[self.lib_id]
        if key in pins:
            px, py, _ = pins[key]
        else:
            (px, py, _), = [v for v in pins.values() if v[2] == key]
        a = math.radians(self.angle)
        rx = px * math.cos(a) - py * math.sin(a)
        ry = px * math.sin(a) + py * math.cos(a)
        return (round(self.at[0] + rx, 4), round(self.at[1] - ry, 4))

    def pins_named(self):
        return self.sch.pins[self.lib_id]


# ---------------------------------------------------------------- the sheet

ESP_NETS = {"3V3": "+3V3", "GND": "GND", "IO21": "SDA", "IO22": "SCL", "IO4": "ONEWIRE"}


def place_devkit(sch, lib_id, ref, at, body, caption):
    top, bottom = body
    x, y = at
    u = sch.symbol(lib_id, ref, CUSTOM[lib_id.split(":")[1]]["value"], at,
                   footprint=CUSTOM[lib_id.split(":")[1]]["footprint"],
                   fields={"Reference": (x, y - top - 2.54, ""),
                           "Value": (x, y - bottom + 2.54, "")})
    for num, (px, py, name) in u.pins_named().items():
        xy = u.pin(num)
        net = ESP_NETS.get(name)
        if net:
            sch.attach(xy, 1 if px > 0 else -1, net, label_stub=10.16)
        else:
            sch.no_connect(xy)
    sch.text(caption, (x - 17.78, y - bottom + 5.08))
    return u


def place_breakout(sch, name, ref, at, nets, notes=()):
    lib_id = f"{LIB}:{name}"
    spec = CUSTOM[name]
    top, bottom = BODIES[name]
    x, y = at
    u = sch.symbol(lib_id, ref, spec["value"], at, footprint=spec["footprint"],
                   fields={"Reference": (x, y - top - 1.27, ""),
                           "Value": (x, y - bottom + 2.54, "")})
    for num, (px, py, pname) in u.pins_named().items():
        net = nets[pname]
        if net is None:
            sch.no_connect(u.pin(num))
        else:
            sch.attach(u.pin(num), -1, net)
    for i, note in enumerate(notes):
        sch.text(note, (x + 10.16, y - top + 1.27 + i * 2.54))
    return u


BODIES = {}


def build_libraries():
    sym_entries = []
    for name, spec in CUSTOM.items():
        sym, pins, body = box_symbol(name, spec["ref"], spec["value"], spec["footprint"],
                                     spec["description"], spec["left"], spec.get("right", ()),
                                     spec.get("width", 20.32))
        BODIES[name] = body
        sym_entries.append((name, sym, pins))
    lib = ["kicad_symbol_lib", ["version", 20241209], ["generator", Q("sentinel_gen")],
           ["generator_version", Q("9.0")], *[s for _, s, _ in sym_entries]]
    (HERE / f"{LIB}.kicad_sym").write_text(dump(lib) + "\n")

    pretty = HERE / f"{LIB}.pretty"
    pretty.mkdir(exist_ok=True)
    # U1 is caliper-measured: 28.5 x 51.7 mm PCB, USB-C tip 53.18 mm from the
    # antenna end, which is 6 mm beyond the first pin row. U2 is approximate.
    for name, rows, width, antenna, length, usb_tip, marker_side, descr in (
            ("ESP32_DevKit_30pin", 15, 28.5, 6.0, 51.7, 53.18 - 6.0, -1,
             "Socket for a 30-pin DOIT-style ESP32 devkit (USB-C, CH340C), 2x15, 2.54 mm pitch, "
             "25.4 mm row spacing. Pads 1-15 left row, 16-30 right row, antenna end up. "
             "Devkit 28.5 x 51.7 mm (53.18 mm to the USB-C tip)."),
            ("ESP32_DevKit_38pin", 19, 28.0, 54.4 - 18 * G - 2.5, 54.4, None, 1,
             "Socket for a 38-pin ESP32-DevKitC-style devkit (micro-USB, CP2102), 2x19, 2.54 mm pitch, "
             "25.4 mm row spacing. Pads 1-19 left row, 20-38 right row, antenna end up. "
             "Outline approximate (28 x 54.4 mm).")):
        fp = devkit_footprint(name, rows, width, antenna, length, descr, usb_tip, marker_side)
        (pretty / f"{name}.kicad_mod").write_text(dump(fp) + "\n")

    (HERE / "sym-lib-table").write_text(
        '(sym_lib_table\n\t(version 7)\n\t(lib (name "sentinel")(type "KiCad")'
        '(uri "${KIPRJMOD}/sentinel.kicad_sym")(options "")(descr "Sentinel carrier board parts"))\n'
        # A minimal global table may lack Mechanical (mounting holes); naming
        # it here keeps ERC free of missing-library warnings everywhere.
        '\t(lib (name "Mechanical")(type "KiCad")(uri "${KICAD9_SYMBOL_DIR}/Mechanical.kicad_sym")'
        '(options "")(descr "Mechanical parts"))\n)\n')
    (HERE / "fp-lib-table").write_text(
        '(fp_lib_table\n\t(version 7)\n\t(lib (name "sentinel")(type "KiCad")'
        '(uri "${KIPRJMOD}/sentinel.pretty")(options "")(descr "Sentinel carrier board footprints"))\n)\n')
    return {f"{LIB}:{n}": (s, p) for n, s, p in sym_entries}


def build_schematic(custom):
    sch = Schematic()
    for lib_id, (sym, pins) in custom.items():
        renamed = [sym[0], Q(lib_id)] + sym[2:]
        sch.use(lib_id, renamed, pins)
    for lib, name in (("power", "+3V3"), ("power", "GND"), ("power", "PWR_FLAG"),
                      ("Device", "R"), ("Device", "C_Polarized"), ("Mechanical", "MountingHole")):
        sym, pins = stock_symbol(lib, name)
        sch.use(f"{lib}:{name}", sym, pins)

    # Laid out for US Letter landscape at full scale, so the sheet can be
    # printed and breadboarded from. Item order is fixed: UUIDs come from it.
    # ---- Block: ESP32 sockets
    sch.box((13.97, 13.97), (137.16, 92.71))
    sch.text("ESP32 DEVKIT SOCKETS", (16.51, 16.51), 2.0, bold=True)
    sch.text("Fit headers for ONE devkit only (U1 or U2). The two footprints overlap,\n"
             "offset one pitch (2.54 mm) so no holes coincide. Pins as seen from the\n"
             "component side, antenna end up. Powered by the devkit's USB; VIN/5V open.",
             (16.51, 20.32))
    place_devkit(sch, f"{LIB}:ESP32_DevKit_30pin", "U1", (43.18, 57.15),
                 BODIES["ESP32_DevKit_30pin"], "30-pin DOIT (USB-C, CH340C), 2x15 - default")
    place_devkit(sch, f"{LIB}:ESP32_DevKit_38pin", "U2", (104.14, 57.15),
                 BODIES["ESP32_DevKit_38pin"], "38-pin DevKitC (micro-USB, CP2102), 2x19")

    # ---- Block: I2C breakouts
    sch.box((139.7, 13.97), (204.47, 160.02))
    sch.text("I²C BREAKOUTS\n(SDA = GPIO21, SCL = GPIO22)", (142.24, 16.51), 2.0, bold=True)
    bx = 168.91
    place_breakout(sch, "BME280_Breakout", "J1", (bx, 39.37),
                   {"VCC": "+3V3", "GND": "GND", "SCL": "SCL", "SDA": "SDA", "CSB": "+3V3", "SDO": "GND"},
                   ["CSB→+3V3: I²C mode", "SDO→GND: addr 0x76", "Keep far from ESP32",
                    "(self-heating)"])
    place_breakout(sch, "SSD1306_Breakout", "J2", (bx, 62.23),
                   {"GND": "GND", "VCC": "+3V3", "SCL": "SCL", "SDA": "SDA"},
                   ["addr 0x3C"])
    place_breakout(sch, "VEML7700_Breakout", "J3", (bx, 82.55),
                   {"VIN": "+3V3", "3Vo": None, "GND": "GND", "SCL": "SCL", "SDA": "SDA"},
                   ["addr 0x10", "3Vo unconnected"])
    place_breakout(sch, "OPT3001_Breakout", "J4", (bx, 107.95),
                   {"VCC": "+3V3", "GND": "GND", "SCL": "SCL", "SDA": "SDA", "INT": None, "ADD": "GND"},
                   ["ADD→GND: addr 0x44", "INT unconnected", "Firmware detects",
                    "either light sensor"])

    # Optional I2C pull-ups
    sch.text("Optional pull-ups", (142.24, 123.19), 1.5, bold=True)
    for i, (ref, net) in enumerate((("R2", "SDA"), ("R3", "SCL"))):
        x = 152.4 + i * 17.78
        r = sch.symbol("Device:R", ref, "4.7k", (x, 139.7),
                       footprint="Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal",
                       fields={"Reference": (x + 2.54, 138.43, "left"),
                               "Value": (x + 2.54, 140.97, "left")}, dnp=True)
        top, bot = r.pin("1"), r.pin("2")
        sch.wire(top, (top[0], top[1] - 5.08))
        sch.power("+3V3", (top[0], top[1] - 5.08), "up")
        sch.wire(bot, (bot[0], bot[1] + 5.08))
        sch.label(net, (bot[0], bot[1] + 5.08), 0)
    sch.text("R2/R3 normally unfitted (DNP):\nthe breakouts have pull-ups.",
             (142.24, 152.4))

    # ---- Block: 1-Wire
    sch.box((207.01, 13.97), (265.43, 115.57))
    sch.text("1-WIRE  (ONEWIRE = GPIO4)", (209.55, 16.51), 2.0, bold=True)
    rx = 215.9
    r1 = sch.symbol("Device:R", "R1", "4.7k", (rx, 36.83),
                    footprint="Resistor_THT:R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal",
                    fields={"Reference": (rx + 2.54, 35.56, "left"), "Value": (rx + 2.54, 38.1, "left")})
    top, bot = r1.pin("1"), r1.pin("2")
    sch.wire(top, (top[0], top[1] - 5.08))
    sch.power("+3V3", (top[0], top[1] - 5.08), "up")
    sch.wire(bot, (bot[0], bot[1] + 5.08))
    sch.label("ONEWIRE", (bot[0], bot[1] + 5.08), 0)
    sch.text("R1 required:\nbus pull-up", (rx + 10.16, 35.56))
    for i, ref in enumerate(("J5", "J6", "J7")):
        place_breakout(sch, "DS18B20_Pads", ref, (242.57, 59.69 + i * 17.78),
                       {"GND": "GND", "DQ": "ONEWIRE", "VDD": "+3V3"})
    sch.text("Pads for up to 3 probe cables,\nzip-tie slots for strain relief.",
             (209.55, 107.95))

    # ---- Block: power + mechanical
    sch.box((13.97, 95.25), (137.16, 157.48))
    sch.text("POWER & MECHANICAL", (16.51, 97.79), 2.0, bold=True)
    cx = 25.4
    cy = 118.11
    c1 = sch.symbol("Device:C_Polarized", "C1", "10µF", (cx, cy),
                    footprint="Capacitor_THT:CP_Radial_D5.0mm_P2.00mm",
                    fields={"Reference": (cx + 2.54, cy - 1.27, "left"), "Value": (cx + 2.54, cy + 1.27, "left")})
    top, bot = c1.pin("1"), c1.pin("2")
    sch.wire(top, (top[0], top[1] - 5.08))
    sch.power("+3V3", (top[0], top[1] - 5.08), "up")
    sch.wire(bot, (bot[0], bot[1] + 5.08))
    sch.power("GND", (bot[0], bot[1] + 5.08), "down")
    sch.text("C1: bulk decoupling\non +3V3, place near\nthe sensors", (cx + 10.16, cy - 2.54))

    fx = 69.85
    sch.power("+3V3", (fx, cy - 12.7), "up")
    sch.wire((fx, cy - 12.7), (fx, cy - 5.08))
    sch.pwr_flag((fx, cy - 5.08), "down")
    sch.pwr_flag((fx + 12.7, cy), "up")
    sch.wire((fx + 12.7, cy), (fx + 12.7, cy + 7.62))
    sch.power("GND", (fx + 12.7, cy + 7.62), "down")
    sch.text("PWR_FLAG: +3V3 and\nGND come from the\ndevkit's regulator", (fx + 22.86, cy - 2.54))

    for i in range(4):
        hx = 25.4 + i * 15.24
        sch.symbol("Mechanical:MountingHole", f"H{i + 1}", "M3", (hx, 148.59),
                   footprint="MountingHole:MountingHole_3.2mm_M3",
                   fields={"Reference": (hx, 143.51, ""), "Value": (hx, 153.67, "")})
    sch.text("4x M3 mounting holes", (25.4 + 3 * 15.24 + 7.62, 147.32))

    tb = ["title_block", ["title", Q("ESP32 Sentinel carrier board")], ["date", Q("2026-12-11")],
          ["rev", Q("A")], ["company", Q("wine-cellar")],
          ["comment", 1, Q("Generated by gen_schematic.py - edit the script, not the sheet")],
          ["comment", 2, Q("Phase 1: schematic")]]
    sch.write(HERE / f"{PROJECT}.kicad_sch", tb)
    return sch


def write_project():
    """Write the project file, keeping keys owned by others (gen_pcb.py stores
    the board's design rules and net classes here)."""
    pro = HERE / f"{PROJECT}.kicad_pro"
    data = json.loads(pro.read_text()) if pro.exists() else {}
    data.update({
        "meta": {"filename": f"{PROJECT}.kicad_pro", "version": 3},
        "sheets": [[uid("root"), "Root"]],
    })
    data.setdefault("schematic", {"legacy_lib_dir": "", "legacy_lib_list": []})
    data.setdefault("boards", [])
    data.setdefault("text_variables", {})
    pro.write_text(json.dumps(data, indent=2) + "\n")


def footprint_refs(sch_path):
    tree = parse(Path(sch_path).read_text())
    out = []
    for n in tree:
        if isinstance(n, list) and n[0] == "symbol" and isinstance(n[1], list) and n[1][0] == "lib_id":
            props = {c[1]: c[2] for c in n if isinstance(c, list) and c[0] == "property"}
            if not props["Reference"].startswith("#"):
                out.append((props["Reference"], props["Footprint"]))
    return out


def check_footprints(refs):
    try:
        import pcbnew
    except ImportError:
        print("pcbnew not importable; skipped footprint load check")
        return True
    ok = True
    for ref, fp in refs:
        lib, name = fp.split(":")
        libdir = HERE / f"{LIB}.pretty" if lib == LIB else KICAD_FOOTPRINTS / f"{lib}.pretty"
        loaded = pcbnew.FootprintLoad(str(libdir), name) if (libdir / f"{name}.kicad_mod").exists() else None
        if loaded is None:
            ok = False
            print(f"  {ref:4} {fp}: NOT FOUND")
        else:
            print(f"  {ref:4} {fp}: ok ({len(loaded.Pads())} pads)")
    return ok


def main():
    custom = build_libraries()
    build_schematic(custom)
    write_project()
    refs = footprint_refs(HERE / f"{PROJECT}.kicad_sch")
    print(f"Wrote {PROJECT}.kicad_sch with {len(refs)} parts")
    if not check_footprints(refs):
        sys.exit(1)


if __name__ == "__main__":
    main()
