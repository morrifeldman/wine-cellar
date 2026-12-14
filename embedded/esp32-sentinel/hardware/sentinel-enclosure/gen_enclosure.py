# /// script
# requires-python = ">=3.10,<3.13"
# dependencies = ["build123d", "trimesh", "matplotlib"]
# ///
"""Generate the Sentinel enclosure: a base tub and a lid, for MJF PA12.

    uv run gen_enclosure.py

Writes out/sentinel-{base,lid}.{step,stl} and PNG previews in out/.

Coordinates: x and y as on the board seen from the top, in board millimetres
(the board's top-left corner is the origin), except that y points up here, so
board point (x, y) is model point (x, -y). z points up from the bottom of the
base floor.
"""

import math
from pathlib import Path

from build123d import (Axis, Box, Cone, Cylinder, Location, Pos, RectangleRounded,
                       RegularPolygon, Rot, extrude, export_step, export_stl, fillet)

OUT = Path(__file__).resolve().parent / "out"

# ---------------------------------------------------------------- board facts
# Copied from ../sentinel-pcb/gen_pcb.py (which can only run under KiCad's
# python); keep them in step when the board moves.
G = 2.54
W, H = 97.0, 63.0
TOP = -5.5
CORNER_R = 3.0
DEV_X, DEV_Y = 17.0, 2.0
U2_DX = G
PIN_INSET = 1.3
BREAKOUTS = {
    "J2": dict(name="SSD1306 OLED", along=27.4, depth=27.9, pin1=(62.0 - 1.5 * G, 3.0), row=(1, 0), pins=4),
    "J4": dict(name="OPT3001", along=17.1, depth=18.8, pin1=(87.4 + 2.5 * G, 11.0), row=(-1, 0), pins=6),
    "J3": dict(name="VEML7700", along=16.6, depth=16.7, pin1=(87.4 + 2 * G, 32.0), row=(-1, 0), pins=5),
    "J1": dict(name="BME280", along=15.3, depth=11.4, pin1=(70.0 - 2.5 * G, 51.0), row=(1, 0), pins=6),
}
NOTCH = (21.0, 41.0, DEV_Y + 3.5)  # antenna notch: x from, x to, y of its floor
NOTCH_X1 = NOTCH[1]
DS_CENTRES = {"J5": 15.5, "J6": 27.5, "J7": 39.5}
HOLES = [(5.0, TOP + 5.0), (W - 5.0, TOP + 5.0), (5.0, H - 5.0), (W - 5.0, H - 5.0)]
BOARD_T = 1.6

# Devkit PCB outlines (x0, y0, x1, y1), as gen_pcb.py draws them in silk.
U1_CX, U2_CX = DEV_X + 12.7, DEV_X + U2_DX + 12.7
U1_BOX = (U1_CX - 14.25, DEV_Y - 6.0, U1_CX + 14.25, DEV_Y - 6.0 + 51.7)
U2_BOX = (U2_CX - 14.0, DEV_Y - 6.18, U2_CX + 14.0, DEV_Y + 18 * G + 2.5)
U1_USB_TIP = DEV_Y - 6.0 + 53.18  # USB-C receptacle face, 1.48 mm past the devkit PCB


def breakout_body(ref):
    """Body rectangle (x0, y0, x1, y1) in board coordinates, as gen_pcb.py places it."""
    s = BREAKOUTS[ref]
    rx = s["row"][0]
    cx = s["pin1"][0] + rx * (s["pins"] - 1) * G / 2
    y0 = s["pin1"][1] - PIN_INSET
    return (cx - s["along"] / 2, y0, cx + s["along"] / 2, y0 + s["depth"])


def centre(box):
    return ((box[0] + box[2]) / 2, (box[1] + box[3]) / 2)


# ---------------------------------------------------------------- hardware
# Nylon M3 standoff kit. Below the board: PM3x6 pan screw up through the floor
# into an M3x10 F-F standoff; the 10 mm (rather than 6) lets the wall-mounted
# OLED fit beside the board. Above: M3x20+6 M-F standoff, male end through the
# board into the F-F one; the lid sits on its top and a PM3x6 holds it.
STANDOFF_BELOW = 10.0
STANDOFF_ABOVE = 20.0
STANDOFF_AF = 5.5  # hex across flats
M3_CLEAR_D = 3.3
SCREW_LEN = 6.0
SCREW_HEAD_D = 6.0  # PM3 nylon pan head is about 5.5 x 2.4; with print slack
SCREW_HEAD_H = 2.4

# ---------------------------------------------------------------- print rules (MJF PA12)
WALL = 1.6
FLOOR = 1.6
LID_T = 1.6
EDGE_FILLET = 1.5
LID_FILLET = 1.0  # a fillet can't take the lid's full thickness
BOARD_CLEAR = 1.5  # board edge to inner wall
FIT = 0.3  # sliding fit between printed parts

# ---------------------------------------------------------------- stack heights
# The screw needs a deeper counterbore than the floor is thick, so each
# standoff sits on a pad. The pad keeps SCREW_BITE of thread for the standoff
# and a hex pocket stops the standoff turning while the screw goes in.
SCREW_BITE = 4.0  # thread into the F-F standoff
HEX_POCKET_DEPTH = 1.0
HEX_POCKET_AF = STANDOFF_AF + 0.3
COUNTERBORE_DEPTH = SCREW_HEAD_H + 0.2
PAD_D = 10.0
POCKET_FLOOR_Z = COUNTERBORE_DEPTH + (SCREW_LEN - SCREW_BITE)
PAD_TOP_Z = POCKET_FLOOR_Z + HEX_POCKET_DEPTH
BOARD_BOTTOM_Z = POCKET_FLOOR_Z + STANDOFF_BELOW
BOARD_TOP_Z = BOARD_BOTTOM_Z + BOARD_T
LID_Z = BOARD_TOP_Z + STANDOFF_ABOVE  # lid underside
LID_TOP_Z = LID_Z + LID_T
# The wall stops short of the lid so the lid bears on the standoffs, not the wall.
WALL_TOP_Z = LID_Z - FIT
PIN_TAIL = 3.0  # through-hole pins below the board

# Devkit on female sockets (8.5 mm) and its own header plastic (2.5 mm).
SOCKET_H = 8.5
DEVKIT_HEADER_H = 2.5
DEVKIT_PCB_BOTTOM_Z = BOARD_TOP_Z + SOCKET_H + DEVKIT_HEADER_H
DEVKIT_TOP_Z = BOARD_TOP_Z + 17.0  # measured, module shield top

# Breakouts soldered by their pins: header plastic plus their own PCB. MEASURE.
BREAKOUT_TOP_Z = BOARD_TOP_Z + 2.5 + 1.6

# ---------------------------------------------------------------- lid lip
LIP_T = 1.5
LIP_DEPTH = 3.0

# ---------------------------------------------------------------- OLED module (measured)
# Display facing out through a window in the top-edge wall (board y = TOP, the
# antenna end), PCB inside on M2 self-tappers into bosses. Its 4-pin header edge goes at the
# top, which keeps a two-colour module's yellow band on top; the pins point
# into the case and take a Dupont cable.
OLED_W, OLED_H = BREAKOUTS["J2"]["along"], BREAKOUTS["J2"]["depth"]  # along x, along z
OLED_HOLE_DX, OLED_HOLE_DZ = 24.0, 24.0  # centred on the PCB
OLED_PCB_T = 1.2
OLED_GLASS_T = 1.4  # glass and its tape, proud of the OLED PCB face (2.6 mm measured overall)
OLED_GLASS = (26.8, 19.3)
OLED_GLASS_FROM_PIN_EDGE = 4.7
OLED_DISPLAY_H = 15.2  # the lit part, from the glass's top edge; below it is the dark ribbon strip
OLED_WINDOW_INSET = 0.4
OLED_BOSS_D = 3.8
OLED_GLASS_CLEAR = 0.25  # bosses are flattened on the side facing the glass to keep this
OLED_PILOT_D = 1.7
OLED_PILOT_INTO_WALL = 1.0
OLED_BOSS_H = OLED_GLASS_T + 0.3
OLED_FRONT_JOINTS = 1.0  # header solder joints on the display side, along the top edge
OLED_BOARD_CLEAR = 1.0  # OLED PCB back to the board's top edge
OLED_PINS = BREAKOUTS["J2"]["pins"]

# Dupont: header plastic, then a female housing over each pin, then the wires'
# bend. All of it must stay clear, at header height.
DUPONT_SQ = 2.6
DUPONT_REACH = 25.0  # inward from the OLED PCB

# ---------------------------------------------------------------- outline
# The top-edge wall stands off the board far enough for the whole OLED stack
# to sit beyond the board's edge, so it can run from the floor to the lid.
IN_X0, IN_X1 = -BOARD_CLEAR, W + BOARD_CLEAR
IN_Y0, IN_Y1 = TOP - OLED_BOARD_CLEAR - OLED_PCB_T - OLED_BOSS_H, H + BOARD_CLEAR  # board y
IN_R = CORNER_R + BOARD_CLEAR
OUT_R = IN_R + WALL
CX, CY = (IN_X0 + IN_X1) / 2, (IN_Y0 + IN_Y1) / 2
IN_W, IN_H = IN_X1 - IN_X0, IN_Y1 - IN_Y0
# The OLED's wall is thicker so its screw pilots leave 1 mm behind them, the
# MJF minimum; the extra goes outward, leaving every inside clearance alone.
OLED_WALL = 2.0
OUT_W, OUT_H = IN_W + 2 * WALL, IN_H + WALL + OLED_WALL
OUT_CY = CY - (OLED_WALL - WALL) / 2

# ---------------------------------------------------------------- USB opening
# Bottom wall (board y = 63), wide enough for either devkit's plug. It runs up
# to the wall top, which the plug nearly reaches; the lid closes it.
USB_PLUG_W, USB_PLUG_H = 13.0, 8.0  # cable overmold cross-section
USB_MARGIN = 1.0
USB_CX = (U1_CX + U2_CX) / 2
USB_W = USB_PLUG_W + 2 * USB_MARGIN + (U2_CX - U1_CX)
# Receptacle centre: the devkit PCB top plus half a USB-C receptacle (3.2 mm).
USB_Z = DEVKIT_PCB_BOTTOM_Z + 1.6 + 1.6
USB_SLACK_Z = 2.0  # U1/U2 and socket heights vary
USB_Z0 = USB_Z - USB_PLUG_H / 2 - USB_SLACK_Z

# ---------------------------------------------------------------- DS18B20 cable exits
# Notches open from the wall top, so the board drops in with its cables (and
# their probes, too fat for a hole) already soldered; the lid's lip closes
# them from above. Strain relief is the zip tie through the board's slots.
CABLE_W = 4.5
CABLE_Z0 = BOARD_TOP_Z

# ---------------------------------------------------------------- vents near the BME280
BME = breakout_body("J1")
VENT_W = 1.6
VENT_PITCH = 4.0
VENT_Z0, VENT_Z1 = BOARD_TOP_Z - 4.0, BOARD_TOP_Z + 10.0
BOTTOM_VENT_XS = [BME[0] - 2 + i * VENT_PITCH for i in range(6)]
RIGHT_VENT_YS = [44.0 + i * VENT_PITCH for i in range(3)]  # board y; beside the BME280, clear of H4's standoff
LID_VENT_XS = [BME[0] + 1.5 + i * VENT_PITCH for i in range(4)]
LID_VENT_Y = (BME[1] + 1.0, BME[3] - 1.0)

# ---------------------------------------------------------------- ribs
# Thin flat walls warp as the part cools or cures; ribs keep them flat. Usual
# proportions: about 60% of the wall thick, a few walls apart. Only 1.5 mm
# separates the board from the walls, so a rib is shallow wherever the board
# passes it and deep only below the board's pin tails.
RIB_T = 1.0
RIB_PITCH = 16.0
RIB_SHALLOW = 1.0
RIB_DEEP = 3.0
RIB_DEEP_Z1 = BOARD_BOTTOM_Z - PIN_TAIL - 0.5
RIB_Z1 = WALL_TOP_Z - LIP_DEPTH - 0.5  # below the lid's lip
RIB_GAP = 1.5  # to an opening or pad, along the wall
LID_RIB_H = 2.0  # the devkit is 3 mm under the lid, but the ribs keep off it anyway
LID_RIB_YS = (18.0, 42.0)  # board y
LID_RIB_XS = (55.0, 70.0)  # board x; clear of the light windows, across the BME vents

# ---------------------------------------------------------------- lid knockouts
# A ring groove from the underside that stops short of the top, so the lid
# stays closed and plain until the disc inside is cut out. Tough PA12 tears
# rather than snaps, so it takes a knife at any skin; 0.8 mm is JLC3DP's MJF
# minimum wall and so avoids a thin-wall flag.
KNOCKOUT_SKIN = 0.8
KNOCKOUT_GROOVE = 1.2  # ring width; its outer diameter is the hole's

# ---------------------------------------------------------------- light sensor windows
LIGHT_WINDOW_D = 14.0  # knockouts
LIGHT_SENSORS = {ref: centre(breakout_body(ref)) for ref in ("J4", "J3")}

# ---------------------------------------------------------------- RP-SMA knockout
# For a WROOM-32U devkit's external antenna: a 1/4"-36 RP-SMA bulkhead through
# the lid, its hole left closed by a skin on top until knocked out. In the
# top-left corner, between the M3 column, the left lip and the devkit, with
# a flat landing below for the nut and room for the bulkhead's body.
RPSMA_XY = (7.5, 10.0)
RPSMA_D = 6.5
RPSMA_LANDING_D = 12.0
RPSMA_BODY_DEPTH = 12.0

# ---------------------------------------------------------------- OLED placement
# Over the empty J2 area, right of the devkit and its antenna notch, so its
# Dupont cable runs straight in over J2 and away from the light sensors.
OLED_CX = 64.0
# Centred between the floor and the lid's lip, which runs along this wall too.
OLED_Z0 = (FLOOR + LID_Z - LIP_DEPTH - OLED_H) / 2
OLED_Z1 = OLED_Z0 + OLED_H
OLED_CZ = (OLED_Z0 + OLED_Z1) / 2
OLED_FRONT_Y = IN_Y0 + OLED_BOSS_H  # board y grows inward from this wall
OLED_BACK_Y = OLED_FRONT_Y + OLED_PCB_T
OLED_PIN_Z = OLED_Z1 - PIN_INSET
OLED_GLASS_Z1 = OLED_Z1 - OLED_GLASS_FROM_PIN_EDGE
OLED_WINDOW = (OLED_GLASS[0] - 2 * OLED_WINDOW_INSET, OLED_DISPLAY_H - 2 * OLED_WINDOW_INSET)
OLED_WINDOW_CZ = OLED_GLASS_Z1 - OLED_DISPLAY_H / 2


def at(x, y, z=0.0):
    """Location of board point (x, y) at height z."""
    return Pos(x, -y, z)


def box(x0, y0, x1, y1, z0, z1):
    """Box between board-coordinate corners and heights."""
    return at((x0 + x1) / 2, (y0 + y1) / 2, (z0 + z1) / 2) * Box(x1 - x0, y1 - y0, z1 - z0)


def rounded_prism(w, h, r, z0, z1, cy=CY):
    return at(CX, cy, z0) * extrude(RectangleRounded(w, h, r), z1 - z0)


def cylinder(x, y, d, z0, z1):
    return at(x, y, (z0 + z1) / 2) * Cylinder(d / 2, z1 - z0)


def x_cylinder(x0, x1, y, z, d):
    return at((x0 + x1) / 2, y, z) * Rot(0, 90, 0) * Cylinder(d / 2, x1 - x0)


def y_cylinder(y0, y1, x, z, d):
    return at(x, (y0 + y1) / 2, z) * Rot(90, 0, 0) * Cylinder(d / 2, y1 - y0)


def hex_prism(x, y, af, z0, z1):
    return at(x, y, z0) * extrude(RegularPolygon(af / 2, 6, major_radius=False), z1 - z0)


def oled_holes():
    """(x, z) of the OLED's mounting holes."""
    for sx in (-1, 1):
        for sz in (-1, 1):
            yield OLED_CX + sx * OLED_HOLE_DX / 2, OLED_CZ + sz * OLED_HOLE_DZ / 2


def oled_glass_keepout(y0, y1):
    """The glass's outline, grown by OLED_GLASS_CLEAR, as a slab from board y0 to y1."""
    c, (gw, gh) = OLED_GLASS_CLEAR, OLED_GLASS
    return box(OLED_CX - gw / 2 - c, y0, OLED_CX + gw / 2 + c, y1,
               OLED_GLASS_Z1 - gh - c, OLED_GLASS_Z1 + c)


# ---------------------------------------------------------------- parts

def make_base():
    shell = rounded_prism(OUT_W, OUT_H, OUT_R, 0, WALL_TOP_Z, OUT_CY)
    shell = fillet(shell.edges().group_by(Axis.Z)[0], EDGE_FILLET)
    shell -= rounded_prism(IN_W, IN_H, IN_R, FLOOR, WALL_TOP_Z + 1)
    for x, y in HOLES:
        shell += cylinder(x, y, PAD_D, FLOOR - 0.5, PAD_TOP_Z)
        shell -= hex_prism(x, y, HEX_POCKET_AF, POCKET_FLOOR_Z, PAD_TOP_Z + 1)
        shell -= cylinder(x, y, M3_CLEAR_D, -1, PAD_TOP_Z)
        shell -= cylinder(x, y, SCREW_HEAD_D, -1, COUNTERBORE_DEPTH)
    for rib in wall_ribs():
        shell += rib

    bottom_in, bottom_out = IN_Y1 - 1, IN_Y1 + WALL + 1
    shell -= box(USB_CX - USB_W / 2, bottom_in, USB_CX + USB_W / 2, bottom_out, USB_Z0, WALL_TOP_Z + 1)

    left_out, left_in = IN_X0 - WALL - 1, IN_X0 + 1
    for y in DS_CENTRES.values():
        shell -= box(left_out, y - CABLE_W / 2, left_in, y + CABLE_W / 2, CABLE_Z0 + CABLE_W / 2, WALL_TOP_Z + 1)
        shell -= x_cylinder(left_out, left_in, y, CABLE_Z0 + CABLE_W / 2, CABLE_W)

    for x in BOTTOM_VENT_XS:
        shell -= box(x - VENT_W / 2, bottom_in, x + VENT_W / 2, bottom_out, VENT_Z0, VENT_Z1)
    right_in, right_out = IN_X1 - 1, IN_X1 + WALL + 1
    for y in RIGHT_VENT_YS:
        shell -= box(right_in, y - VENT_W / 2, right_out, y + VENT_W / 2, VENT_Z0, VENT_Z1)

    ww, wh = OLED_WINDOW
    top_out, top_in = IN_Y0 - OLED_WALL - 1, IN_Y0 + 1
    shell -= box(OLED_CX - ww / 2, top_out, OLED_CX + ww / 2, top_in,
                 OLED_WINDOW_CZ - wh / 2, OLED_WINDOW_CZ + wh / 2)
    keepout = oled_glass_keepout(IN_Y0, OLED_FRONT_Y + 1)
    for x, z in oled_holes():
        shell += y_cylinder(IN_Y0 - 0.01, OLED_FRONT_Y, x, z, OLED_BOSS_D) - keepout
        shell -= y_cylinder(IN_Y0 - OLED_PILOT_INTO_WALL, OLED_FRONT_Y + 1, x, z, OLED_PILOT_D)
    return shell


def wall_rib_spots(lo, hi, blocked):
    """Rib positions along one straight wall, every RIB_PITCH or so, off blocked spans."""
    spots, t = [], lo
    while t <= hi:
        if all(not (a - RIB_GAP - RIB_T / 2 < t < b + RIB_GAP + RIB_T / 2) for a, b in blocked):
            if not spots or t - spots[-1] >= RIB_PITCH:
                spots.append(t)
        t += 0.5
    return spots


def wall_ribs():
    straight = IN_R + RIB_DEEP  # stay off the rounded corners
    pads = [(h - PAD_D / 2, h + PAD_D / 2) for h in (HOLES[0][0], HOLES[1][0])]
    pads_y = [(h - PAD_D / 2, h + PAD_D / 2) for h in (HOLES[0][1], HOLES[2][1])]
    vents_x = [(x - VENT_W / 2, x + VENT_W / 2) for x in BOTTOM_VENT_XS]
    vents_y = [(y - VENT_W / 2, y + VENT_W / 2) for y in RIGHT_VENT_YS]
    cables = [(y - CABLE_W / 2, y + CABLE_W / 2) for y in DS_CENTRES.values()]
    walls = {  # inner face, inward direction, along x or y, blocked spans
        "usb": (IN_Y1, -1, "x", [(USB_CX - USB_W / 2, USB_CX + USB_W / 2)] + vents_x + pads),
        "oled": (IN_Y0, 1, "x", [(OLED_CX - OLED_W / 2, OLED_CX + OLED_W / 2)] + pads),
        "left": (IN_X0, 1, "y", cables + pads_y),
        "right": (IN_X1, -1, "y", vents_y + pads_y),
    }
    ribs = []
    for face, inward, along, blocked in walls.values():
        lo, hi = (IN_X0, IN_X1) if along == "x" else (IN_Y0, IN_Y1)
        for t in wall_rib_spots(lo + straight, hi - straight, blocked):
            for depth, z1 in ((RIB_SHALLOW, RIB_Z1), (RIB_DEEP, RIB_DEEP_Z1)):
                inner = face + inward * depth
                a, b = sorted((face - inward * 0.5, inner))
                if along == "x":
                    ribs.append(box(t - RIB_T / 2, a, t + RIB_T / 2, b, FLOOR - 0.5, z1))
                else:
                    ribs.append(box(a, t - RIB_T / 2, b, t + RIB_T / 2, FLOOR - 0.5, z1))
    return ribs


def lid_ribs():
    z0, z1 = LID_Z - LID_RIB_H, LID_Z + 0.01
    x0, x1, y0, y1 = IN_X0 + FIT + 0.5, IN_X1 - FIT - 0.5, IN_Y0 + FIT + 0.5, IN_Y1 - FIT - 0.5
    ribs = [box(x0, y - RIB_T / 2, x1, y + RIB_T / 2, z0, z1) for y in LID_RIB_YS]
    ribs += [box(x - RIB_T / 2, y0, x + RIB_T / 2, y1, z0, z1) for x in LID_RIB_XS]
    rib = ribs[0]
    for r in ribs[1:]:
        rib += r
    m = RIB_GAP
    dx0, dy0 = min(U1_BOX[0], U2_BOX[0]) - m, min(U1_BOX[1], U2_BOX[1]) - m
    dx1, dy1 = max(U1_BOX[2], U2_BOX[2]) + m, max(U1_BOX[3], U2_BOX[3]) + m
    rib -= box(dx0, dy0, dx1, dy1, z0 - 1, z1 + 1)
    for x, y in LIGHT_SENSORS.values():
        rib -= cylinder(x, y, LIGHT_WINDOW_D + 6, z0 - 1, z1 + 1)  # keep out of the view cone
    rib -= cylinder(*RPSMA_XY, RPSMA_LANDING_D + 2 * m, z0 - 1, z1 + 1)
    for x, y in HOLES:
        rib -= cylinder(x, y, STANDOFF_AF * 2 / math.sqrt(3) + 2 * m, z0 - 1, z1 + 1)
    for x in LID_VENT_XS:
        rib -= box(x - VENT_W / 2 - m, LID_VENT_Y[0] - m, x + VENT_W / 2 + m, LID_VENT_Y[1] + m, z0 - 1, z1 + 1)
    return rib


def knockout(x, y, d):
    z0, z1 = LID_Z - 1, LID_TOP_Z - KNOCKOUT_SKIN
    return cylinder(x, y, d, z0, z1) - cylinder(x, y, d - 2 * KNOCKOUT_GROOVE, z0 - 1, z1 + 1)


def make_lid():
    lid = rounded_prism(OUT_W, OUT_H, OUT_R, LID_Z, LID_TOP_Z, OUT_CY)
    lid = fillet(lid.edges().group_by(Axis.Z)[-1], LID_FILLET)
    lip_out = (IN_W - 2 * FIT, IN_H - 2 * FIT, IN_R - FIT)
    lip_in = (lip_out[0] - 2 * LIP_T, lip_out[1] - 2 * LIP_T, lip_out[2] - LIP_T)
    lip = rounded_prism(*lip_out, LID_Z - LIP_DEPTH, LID_Z + 0.01)
    lip -= rounded_prism(*lip_in, LID_Z - LIP_DEPTH - 1, LID_Z + 1)
    lip -= box(USB_CX - USB_W / 2 - FIT, H - 5, USB_CX + USB_W / 2 + FIT, H + 5, LID_Z - LIP_DEPTH - 1, LID_Z + 1)
    lid += lip
    lid += lid_ribs()

    for x, y in HOLES:
        lid -= cylinder(x, y, M3_CLEAR_D, LID_Z - 1, LID_TOP_Z + 1)

    for x, y in LIGHT_SENSORS.values():
        lid -= knockout(x, y, LIGHT_WINDOW_D)

    for x in LID_VENT_XS:
        lid -= box(x - VENT_W / 2, LID_VENT_Y[0], x + VENT_W / 2, LID_VENT_Y[1], LID_Z - 1, LID_TOP_Z + 1)
    lid -= knockout(*RPSMA_XY, RPSMA_D)
    return lid


def make_mockups():
    """Stand-ins for the board and what sits on it, to check clearances."""
    parts = {"board": box(0, TOP, W, H, BOARD_BOTTOM_Z, BOARD_TOP_Z)}
    x0, y0 = min(U1_BOX[0], U2_BOX[0]), min(U1_BOX[1], U2_BOX[1])
    x1, y1 = max(U1_BOX[2], U2_BOX[2]), max(U1_BOX[3], U2_BOX[3])
    parts["devkit"] = box(x0, y0, x1, y1, BOARD_TOP_Z, DEVKIT_TOP_Z)
    parts["usb plug"] = box(U1_CX - USB_PLUG_W / 2, U1_USB_TIP, U1_CX + USB_PLUG_W / 2, H + 25,
                            USB_Z - USB_PLUG_H / 2, USB_Z + USB_PLUG_H / 2)
    oled = box(OLED_CX - OLED_W / 2, OLED_FRONT_Y, OLED_CX + OLED_W / 2, OLED_BACK_Y, OLED_Z0, OLED_Z1)
    oled += box(OLED_CX - OLED_GLASS[0] / 2, OLED_FRONT_Y - OLED_GLASS_T, OLED_CX + OLED_GLASS[0] / 2,
                OLED_FRONT_Y, OLED_GLASS_Z1 - OLED_GLASS[1], OLED_GLASS_Z1)
    parts["oled"] = oled
    hw = OLED_PINS * G / 2
    parts["oled dupont"] = box(OLED_CX - hw, OLED_BACK_Y, OLED_CX + hw, OLED_BACK_Y + DUPONT_REACH,
                               OLED_PIN_Z - DUPONT_SQ / 2, OLED_PIN_Z + DUPONT_SQ / 2)
    for ref in ("J1", "J3", "J4"):
        parts[ref] = box(*breakout_body(ref), BREAKOUT_TOP_Z - 1.6, BREAKOUT_TOP_Z)
    parts["standoffs"] = []
    for x, y in HOLES:
        parts["standoffs"].append(hex_prism(x, y, STANDOFF_AF, POCKET_FLOOR_Z, BOARD_BOTTOM_Z))
        parts["standoffs"].append(hex_prism(x, y, STANDOFF_AF, BOARD_TOP_Z, LID_Z))
    return parts


def light_cones():
    """What each light sensor sees through its window: a cone from the chip."""
    cones = {}
    for ref, (x, y) in LIGHT_SENSORS.items():
        h = LID_Z - BREAKOUT_TOP_Z
        cones[ref] = at(x, y, BREAKOUT_TOP_Z) * Cone(0.01, LIGHT_WINDOW_D / 2, h, align=None)
    return cones


# ---------------------------------------------------------------- checks

def check(base, lid, mock):
    print("\nInterference (mm³ of overlap; only problems are listed):")
    for name, part in mock.items():
        if name == "usb plug":
            continue
        solids = part if isinstance(part, list) else [part]
        for shell_name, shell in (("base", base), ("lid", lid)):
            v = sum((shell & s).volume for s in solids)
            if v > 1e-3:
                print(f"  {name} x {shell_name}: {v:.2f}")
    plug = mock["usb plug"]
    print(f"  usb plug x base: {(base & plug).volume:.2f}   usb plug x lid: {(lid & plug).volume:.2f}")
    for ref, cone in light_cones().items():
        for name in ("oled", "oled dupont"):
            v = (cone & mock[name]).volume
            print(f"  {ref} view cone x {name}: {v:.2f}")

    below = cylinder(*RPSMA_XY, RPSMA_LANDING_D, LID_Z - RPSMA_BODY_DEPTH, LID_Z - 0.01)
    hits = {name: sum((below & s).volume for s in (p if isinstance(p, list) else [p])) for name, p in mock.items()}
    hits["lid"], hits["base"] = (lid & below).volume, (base & below).volume
    x, y = RPSMA_XY
    r = RPSMA_LANDING_D / 2
    h1 = min(HOLES, key=lambda h: math.dist(h, RPSMA_XY))
    print(f"\nRP-SMA knockout at board ({x}, {y}), {RPSMA_LANDING_D} mm landing x {RPSMA_BODY_DEPTH} mm deep: "
          f"overlaps {', '.join(n for n, v in hits.items() if v > 1e-3) or 'nothing'}")
    print(f"  landing edge to: devkit {min(U1_BOX[0], U2_BOX[0]) - (x + r):.1f}, "
          f"lip {x - r - (IN_X0 + FIT + LIP_T):.1f}, M3 column {math.dist(h1, RPSMA_XY) - r - STANDOFF_AF / math.sqrt(3):.1f}, "
          f"lid screw head {math.dist(h1, RPSMA_XY) - RPSMA_D / 2 - SCREW_HEAD_D / 2:.1f} (hole edge, on top)")

    print("\nOLED bosses to the glass edge:")
    keepout = oled_glass_keepout(IN_Y0, OLED_FRONT_Y + 1)
    for x, z in oled_holes():
        dx = max(abs(x - OLED_CX) - OLED_GLASS[0] / 2, 0)
        dz = max(OLED_GLASS_Z1 - OLED_GLASS[1] - z, z - OLED_GLASS_Z1, 0)
        gap = math.hypot(dx, dz) - OLED_BOSS_D / 2
        boss = y_cylinder(IN_Y0, OLED_FRONT_Y, x, z, OLED_BOSS_D)
        cut = (boss & keepout).volume > 1e-6
        # A flat's distance from the hole centre leaves this much around the pilot.
        pilot_wall = (dz - OLED_GLASS_CLEAR if cut else OLED_BOSS_D / 2) - OLED_PILOT_D / 2
        print(f"  boss at (x {x:.1f}, z {z:.1f}): {max(gap, OLED_GLASS_CLEAR) if cut else gap:.2f} mm"
              f"{' (flattened)' if cut else ''}, pilot wall {pilot_wall:.2f} mm at its thinnest")

    devkit_x1 = max(U1_BOX[2], U2_BOX[2])
    hw = OLED_PINS * G / 2
    print("\nDimensions:")
    print(f"  outside            {OUT_W:.1f} x {OUT_H:.1f} x {LID_TOP_Z:.1f} mm (w x d x h, screw heads extra)")
    print(f"  inside             {IN_W:.1f} x {IN_H:.1f} mm, floor top z={FLOOR:.1f}, lid underside z={LID_Z:.1f}")
    print(f"  board              bottom z={BOARD_BOTTOM_Z:.1f}, top z={BOARD_TOP_Z:.1f}; "
          f"pin tails {BOARD_BOTTOM_Z - PIN_TAIL - PAD_TOP_Z:.1f} above pads; lid {LID_Z - BOARD_TOP_Z:.1f} above")
    print(f"  wall               {WALL}, floor {FLOOR}, lid {LID_T} mm; wall top z={WALL_TOP_Z:.1f}")
    print(f"  devkit top         z={DEVKIT_TOP_Z:.1f}: {LID_Z - DEVKIT_TOP_Z:.1f} below lid")
    ox0, ox1 = OLED_CX - OLED_W / 2, OLED_CX + OLED_W / 2
    print(f"  OLED               z={OLED_Z0:.1f}..{OLED_Z1:.1f}, x={ox0:.1f}..{ox1:.1f}, "
          f"PCB board y={OLED_FRONT_Y:.1f}..{OLED_BACK_Y:.1f}; "
          f"{TOP - OLED_BACK_Y:.1f} beyond the board edge, {OLED_Z0 - FLOOR:.1f} above the floor, "
          f"{LID_Z - LIP_DEPTH - OLED_Z1:.1f} below the lid's lip")
    sx0 = max(x for x, y in HOLES if x < W / 2) + STANDOFF_AF / math.sqrt(3)
    sx1 = min(x for x, y in HOLES if x > W / 2) - STANDOFF_AF / math.sqrt(3)
    print(f"  OLED along x       {ox0 - devkit_x1:.1f} right of the devkit, {ox0 - NOTCH_X1:.1f} right of the "
          f"antenna notch, {ox0 - sx0:.1f} / {sx1 - ox1:.1f} from the M3 columns")
    print(f"  OLED joints        {OLED_BOSS_H - OLED_FRONT_JOINTS:.1f} mm from the wall's inner face; "
          f"glass {OLED_BOSS_H - OLED_GLASS_T:.1f} mm")
    print(f"  OLED window        {OLED_WINDOW[0]:.1f} x {OLED_WINDOW[1]:.1f} mm, z={OLED_WINDOW_CZ - OLED_WINDOW[1] / 2:.1f}.."
          f"{OLED_WINDOW_CZ + OLED_WINDOW[1] / 2:.1f}")
    near_x = min(x - LIGHT_WINDOW_D / 2 for x, _ in LIGHT_SENSORS.values())
    print(f"  OLED Dupont        pins z={OLED_PIN_Z:.1f}, envelope x={OLED_CX - hw:.1f}..{OLED_CX + hw:.1f}, "
          f"board y={OLED_BACK_Y:.1f}..{OLED_BACK_Y + DUPONT_REACH:.1f}: "
          f"{LID_Z - OLED_PIN_Z - DUPONT_SQ / 2:.1f} below lid, {OLED_CX - hw - devkit_x1:.1f} right of the devkit, "
          f"{near_x - (OLED_CX + hw):.1f} left of the nearest light window's edge")
    print(f"  USB opening        x={USB_CX - USB_W / 2:.1f}..{USB_CX + USB_W / 2:.1f} "
          f"(board x), z={USB_Z0:.1f}..wall top; receptacle centre est. z={USB_Z:.1f}, "
          f"plug top z={USB_Z + USB_PLUG_H / 2:.1f}")
    print(f"  DS18B20 notches    {CABLE_W} mm wide, z={CABLE_Z0:.1f}..wall top ({WALL_TOP_Z - CABLE_Z0:.1f} tall)")
    print(f"  USB-C face         {H + BOARD_CLEAR + WALL - U1_USB_TIP:.1f} mm inside the case's outer face")
    for ref, (x, y) in LIGHT_SENSORS.items():
        half = math.degrees(math.atan(LIGHT_WINDOW_D / 2 / (LID_Z - BREAKOUT_TOP_Z)))
        print(f"  {ref} window          at board ({x:.1f}, {y:.1f}), sensor ~{LID_Z - BREAKOUT_TOP_Z:.1f} "
              f"below lid: field of view ~±{half:.0f}°")


# ---------------------------------------------------------------- previews

def render(path, shapes, title, elev=28, azim=-60, section=None, size=(1200, 900)):
    """Z-buffered orthographic render of [(shape, colour)]. matplotlib's 3D
    painter sorting mangles long CAD triangles, so this rasterises itself."""
    import numpy as np
    from matplotlib.colors import to_rgb
    from PIL import Image, ImageDraw

    el, az = math.radians(elev), math.radians(azim)
    eye = np.array([math.cos(el) * math.cos(az), math.cos(el) * math.sin(az), math.sin(el)])
    right = np.array([-math.sin(az), math.cos(az), 0.0])
    up = np.cross(eye, right)
    light = eye + 0.6 * up - 0.4 * right
    light /= np.linalg.norm(light)

    meshes = []
    for shape, colour in shapes:
        if section is not None:
            shape = shape & section
            if shape.volume < 1e-6:
                continue
        verts, faces = shape.tessellate(0.1, 0.3)
        v = np.array([(p.X, p.Y, p.Z) for p in verts])
        f = np.array(faces)
        n = np.cross(v[f[:, 1]] - v[f[:, 0]], v[f[:, 2]] - v[f[:, 0]])
        n /= np.maximum(np.linalg.norm(n, axis=1, keepdims=True), 1e-12)
        shade = 0.35 + 0.65 * np.abs(n @ light)
        meshes.append((v, f, np.outer(shade, to_rgb(colour))))

    ss = 2  # supersampling
    w, h = size[0] * ss, size[1] * ss
    allv = np.vstack([m[0] for m in meshes])
    sx, sy = allv @ right, allv @ up
    scale = 0.9 * min(w / np.ptp(sx), h / np.ptp(sy))
    ox, oy = w / 2 - scale * (sx.max() + sx.min()) / 2, h / 2 + scale * (sy.max() + sy.min()) / 2
    img = np.ones((h, w, 3))
    zbuf = np.full((h, w), -np.inf)
    for v, f, cols in meshes:
        px = np.column_stack([ox + scale * (v @ right), oy - scale * (v @ up), v @ eye])
        for tri, col in zip(px[f], cols):
            x0, y0 = np.floor(tri[:, :2].min(0)).astype(int)
            x1, y1 = np.ceil(tri[:, :2].max(0)).astype(int)
            x0, y0, x1, y1 = max(x0, 0), max(y0, 0), min(x1, w - 1), min(y1, h - 1)
            if x1 < x0 or y1 < y0:
                continue
            (ax_, ay, az_), (bx, by, bz), (cx, cy, cz) = tri
            den = (by - cy) * (ax_ - cx) + (cx - bx) * (ay - cy)
            if abs(den) < 1e-9:
                continue
            gx, gy = np.meshgrid(np.arange(x0, x1 + 1) + 0.5, np.arange(y0, y1 + 1) + 0.5)
            l1 = ((by - cy) * (gx - cx) + (cx - bx) * (gy - cy)) / den
            l2 = ((cy - ay) * (gx - cx) + (ax_ - cx) * (gy - cy)) / den
            l3 = 1 - l1 - l2
            inside = (l1 >= 0) & (l2 >= 0) & (l3 >= 0)
            z = l1 * az_ + l2 * bz + l3 * cz
            zb = zbuf[y0:y1 + 1, x0:x1 + 1]
            hit = inside & (z > zb)
            zb[hit] = z[hit]
            img[y0:y1 + 1, x0:x1 + 1][hit] = col

    # Dark outlines where depth jumps, so stacked parts read apart.
    zf = np.where(np.isinf(zbuf), zbuf[np.isfinite(zbuf)].min() - 50, zbuf)
    edge = (np.abs(np.diff(zf, axis=0, prepend=zf[:1])) > 1.5) | (np.abs(np.diff(zf, axis=1, prepend=zf[:, :1])) > 1.5)
    img[edge] *= 0.25
    out = Image.fromarray((img * 255).astype(np.uint8)).resize(size, Image.LANCZOS)
    ImageDraw.Draw(out).text((12, 10), title, fill=(0, 0, 0))
    out.save(path)
    print(f"  {path}")


def mesh_report(path):
    import trimesh
    m = trimesh.load(path)
    print(f"  {path.name}: watertight={m.is_watertight} winding={m.is_winding_consistent} "
          f"volume={m.volume / 1000:.1f} cm³ bodies={len(m.split())}")


def shape_mesh(shape, colour):
    import trimesh
    verts, tris = shape.tessellate(0.05, 0.2)
    mesh = trimesh.Trimesh([(v.X, v.Y, v.Z) for v in verts], tris)
    mesh.visual.face_colors = [int(colour[i:i + 2], 16) for i in (1, 3, 5)] + [255]
    return mesh


def export_viewer(path, shapes):
    """A single HTML page that spins the coloured assembly in any browser."""
    import base64
    import trimesh
    scene = trimesh.Scene([shape_mesh(s, c) for s, c in shapes])
    # glTF is y-up; the model is z-up.
    scene.apply_transform(trimesh.transformations.rotation_matrix(-math.pi / 2, (1, 0, 0)))
    glb = base64.b64encode(scene.export(file_type="glb")).decode()
    path.write_text(f"""<!DOCTYPE html>
<html><head><meta charset="utf-8"><title>Sentinel enclosure</title>
<script type="module" src="https://ajax.googleapis.com/ajax/libs/model-viewer/4.0.0/model-viewer.min.js"></script>
<style>body{{margin:0;background:#1b1b1f}}model-viewer{{width:100vw;height:100vh}}</style></head>
<body><model-viewer src="data:model/gltf-binary;base64,{glb}" camera-controls shadow-intensity="1"
exposure="1.1" camera-orbit="-35deg 65deg auto"></model-viewer></body></html>
""")
    print(f"  {path}")


def main():
    OUT.mkdir(exist_ok=True)
    base, lid, mock = make_base(), make_lid(), make_mockups()
    for name, part in (("base", base), ("lid", lid)):
        assert part.is_valid, f"{name} is not a valid solid"
        export_step(part, OUT / f"sentinel-{name}.step")
        export_stl(part, OUT / f"sentinel-{name}.stl", tolerance=0.02, angular_tolerance=0.2)
    check(base, lid, mock)

    print("\nMeshes:")
    for name in ("base", "lid"):
        mesh_report(OUT / f"sentinel-{name}.stl")

    print("\nPreviews:")
    shell = "#7a1f2b"
    render(OUT / "base.png", [(base, shell)], "Base", elev=35, azim=-60)
    render(OUT / "base-left.png", [(base, shell)], "Base: DS18B20 cable exits and USB", elev=20, azim=-140)
    render(OUT / "base-oled.png", [(base, shell)], "Base: OLED window in the antenna-end wall", elev=20, azim=55)
    render(OUT / "lid-top.png", [(lid, shell)], "Lid, top", elev=40, azim=-60)
    render(OUT / "lid-underside.png", [(Rot(180, 0, 0) * lid, shell)], "Lid, underside", elev=40, azim=-60)

    colours = {"board": "#2e7d32", "devkit": "#455a64", "usb plug": "#222222", "oled": "#1565c0",
               "oled dupont": "#f9a825", "J1": "#8e24aa", "J3": "#6d4c41", "J4": "#6d4c41",
               "standoffs": "#e0e0e0"}
    inside = [(s, colours[name]) for name, part in mock.items()
              for s in (part if isinstance(part, list) else [part])]
    exploded = [(base, shell), (Pos(0, 0, 60) * lid, shell)] + inside
    render(OUT / "assembly-exploded.png", exploded, "Exploded: lid lifted 60 mm", elev=30, azim=-120)

    export_viewer(OUT / "viewer-exploded.html", exploded)
    export_viewer(OUT / "viewer-base.html", [(base, shell)] + inside)

    assembled = [(base, shell), (lid, shell)] + inside
    keep = at(OLED_CX - 100, OUT_CY, LID_TOP_Z / 2) * Box(200, OUT_H + 20, LID_TOP_Z + 20)
    render(OUT / "section-oled.png", assembled, f"Section at x={OLED_CX:.1f} through the OLED, seen from the right",
           elev=12, azim=0, section=keep)
    for cut_y, label in ((20.0, "devkit-j4"), (60.5, "usb")):
        keep = at(CX, cut_y - 50, LID_TOP_Z / 2) * Box(OUT_W + 20, 100, LID_TOP_Z + 20)
        render(OUT / f"section-{label}.png", assembled, f"Section at board y={cut_y:.1f}, seen from the USB end",
               elev=12, azim=-90, section=keep)

if __name__ == "__main__":
    main()
