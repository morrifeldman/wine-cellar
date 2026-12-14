# Sentinel enclosure

A two-part case for the sentinel carrier board (`../sentinel-pcb`): a base tub
and a flat lid, for 3D printing. It sits loose on a shelf. The OLED mounts
inside the antenna-end wall (the board's top edge, opposite the USB end),
beyond the board's edge and right of the devkit, and shows through a window in
it. The lid has knockout windows over the two light sensors, vents over the
BME280, and a knockout for an RP-SMA antenna bulkhead. The base also has the USB opening, notches
for the three DS18B20 cables, and side vents near the BME280.

`gen_enclosure.py` builds both parts with build123d from the board's own
coordinates (copied from `gen_pcb.py`; keep them in step when the board moves).

## Hardware stack

From the bottom, at each of the board's four M3 holes:

1. PM3×6 nylon pan screw, up through the base floor (head in a counterbore, so the base sits flat)
2. M3×10 F-F nylon standoff, in a hex pocket on a floor pad
3. The board (1.6 mm)
4. M3×20+6 M-F nylon standoff, male end through the board into the F-F one
5. The lid, resting on the standoff tops
6. PM3×6 nylon pan screw, down through the lid (heads stay proud)

The OLED screws to four bosses on the inside of the antenna-end wall with M2×4
self-tapping screws, display facing out. Its header edge goes at the top, which
puts the yellow band of a two-colour module on top. The header pins point into
the case and take a Dupont cable; about 25 mm inward from the OLED at header
height is kept clear for the housings and the wires' bend. It runs straight in
over J2, clear of the devkit and the light sensors. At the board end, fit J2 with a right-angle male
header or solder the wires to its pads: a vertical header plus a Dupont housing
stands about 23 mm tall, more than the 20 mm under the lid.

Assembly: fit the standoffs to the board, solder the DS18B20 cables, then drop
the board into the base with the cables sliding down their notches and screw it
from below. Then screw the OLED to the wall (its header pins overhang the
board's edge, so the board can't go in after it) and plug in its cable. The zip
ties through the board's slots are the DS18B20 cables' strain relief; the
notches only guide them.

The lid's three knockouts (the two 14 mm light-sensor windows and the 6.5 mm
RP-SMA hole) are rings cut from the underside: a 1.2 mm groove whose outer
edge is the hole, leaving a 0.8 mm skin on top, so the lid looks plain until
one is opened. Nylon is too tough to push out: run a hobby knife round the
groove from inside, which guides the blade.
In wet places, cover an opened light window with clear tape.

The knockout in the lid's top-left corner is for a WROOM-32U devkit's external
antenna: a U.FL pigtail to a 1/4"-36 RP-SMA bulkhead. Below it is a 12 mm
flat for the nut and washer, with 12 mm of free space under the lid for the
bulkhead's body.

## Measured, and still to measure

The OLED figures are measured: holes 24.0 × 24.0 mm, glass 26.8 × 19.3 × 1.4 mm (2.6 mm with the 1.2 mm PCB)
starting 4.7 mm below the header edge, lit area its top 15.2 mm. The lower
bosses are flattened on the side facing the glass, clearing it by 0.25 mm. The script
prints all the clearances. Still guesses:

- Height of the soldered light-sensor breakouts (`BREAKOUT_TOP_Z`): it sets
  the light windows' field of view
- USB receptacle height above the carrier board (`SOCKET_H`, `DEVKIT_HEADER_H`)
- DS18B20 cable diameter (`CABLE_W`)

## Printing (JLC3DP)

MJF, PA12 nylon (grey or dyed black), no supports needed. Walls, floor and lid
are 1.6 mm, the OLED wall 2 mm; the smallest features are the 1.6 mm vent slots
and the lower OLED bosses' flats, 0.85 mm from their pilot holes. JLC3DP warns
that thin flat enclosures warp, so 1 mm ribs stiffen the inside: vertical on
the walls (1 mm deep beside the board, 3 mm below its pin tails) and a 2 mm
grid under the lid, all clear of the board, devkit, OLED, vents and windows. Order `out/sentinel-base.stl` and `out/sentinel-lid.stl`
(or the STEP files) in their modelled orientation.

## Regenerating

```bash
uv run gen_enclosure.py
```

uv reads the dependencies from the script header. The script writes
`out/sentinel-{base,lid}.{step,stl}`, checks the meshes are watertight, prints
the dimensions and interference checks, and renders previews into `out/`.
Nothing in `out/` is committed.
