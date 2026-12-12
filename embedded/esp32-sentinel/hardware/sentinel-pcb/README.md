# Sentinel carrier PCB

A 2-layer carrier board for the cellar environment sensor. An ESP32 devkit and
the sensor breakouts (BME280, SSD1306 OLED, VEML7700, OPT3001) solder straight to
the board by their own pins, because a single-row socket lets them wobble. Only
the ESP32 devkit plugs into female headers. Up to three DS18B20 probe cables solder straight to pads. Everything
runs from the devkit's 3V3 pin, and the board is powered over the devkit's USB.

The board has footprints for two devkits. Fit headers for only one of them:
U1 is the 30-pin DOIT board (USB-C, CH340C) and is the default; U2 is the
38-pin DevKitC (micro-USB, CP2102).

Status: phase 2 (board layout) done: DRC and schematic parity clean. Gerbers come next.

## Files

| File | What |
| --- | --- |
| `gen_schematic.py` | Generates the schematic, libraries and project; edit this, not the outputs |
| `gen_pcb.py` | Generates the board from the schematic's netlist; edit this, not the board |
| `sentinel.kicad_pro`, `sentinel.kicad_sch` | KiCad 9 project and schematic |
| `sentinel.kicad_sym` | Symbols for the devkits, breakouts and DS18B20 pads |
| `sentinel.pretty/` | Footprints for the two devkits (2.54 mm pitch, rows 25.4 mm apart) |
| `sym-lib-table`, `fp-lib-table` | Project library tables |
| `sentinel-schematic.pdf`, `sentinel.svg`, `sentinel-schematic.png` | Rendered schematic, one US Letter landscape sheet that prints at full scale |
| `sentinel.kicad_pcb` | The board, 97 × 68.5 mm, 2 layers |
| `sentinel.kicad_dru` | Custom design rules: fab limits and the U1/U2 courtyard exemption |
| `routing/sentinel.dsn`, `routing/sentinel.ses` | Freerouting input and result the board's tracks come from |
| `sentinel-pcb-top.png`, `sentinel-pcb-bottom.png` | Copper and silkscreen, top and bottom (bottom mirrored) |
| `sentinel-3d-top.png`, `sentinel-3d-bottom.png` | 3D renders (bare board; no 3D models are installed) |

## Regenerating

```bash
python3 gen_schematic.py            # system python3; pcbnew is optional and checks footprints
kicad-cli sch erc --severity-all -o /tmp/erc.rpt sentinel.kicad_sch
kicad-cli sch export pdf -o sentinel-schematic.pdf sentinel.kicad_sch
kicad-cli sch export svg -o . sentinel.kicad_sch
magick -density 200 sentinel-schematic.pdf -background white -flatten sentinel-schematic.png
```

The script is deterministic: running it again produces identical files.

### Board

```bash
python3 gen_pcb.py                  # place, import routing/sentinel.ses, pour, stitch
kicad-cli pcb drc --schematic-parity --severity-all -o /tmp/drc.rpt sentinel.kicad_pcb
```

`gen_pcb.py` reads the netlist through `kicad-cli`, places every footprint from a
table at the top of the script, imports the saved Freerouting session, then
adds the ground pours and stitching vias. It also writes the design rules into
`sentinel.kicad_pro` and `sentinel.kicad_dru`. Output is deterministic (seeded
UUIDs), so a rerun is byte-identical.

The saved session only fits the placement it was routed for. When placement
changes, the script stops and asks for a reroute. Freerouting 2.6 needs Java 25,
which mise can supply for the one command without pinning it anywhere:

```bash
# once: the official release jar
curl -LO https://github.com/freerouting/freerouting/releases/download/v2.6.0/freerouting-2.6.0.jar
FREEROUTING_JAR=$PWD/freerouting-2.6.0.jar JAVA="mise exec java@corretto-25 -- java" \
  python3 gen_pcb.py --route
```

That exports `routing/sentinel.dsn`, runs
`java -jar $FREEROUTING_JAR -de routing/sentinel.dsn -do routing/sentinel.ses -mp 40 --gui.enabled=false`
headless, and imports the result. Freerouting's output varies from run to run,
so check DRC after each reroute. Two things it can't do are handled in the script:
the 0.5 mm board-edge rule is fenced off with keep-out areas, and BME280 VCC→CSB
is hand-routed under its pin row. `python3 gen_pcb.py --no-route` skips routing,
for trying out placement.

Renders (ImageMagick's SVG renderer would also draw KiCad's invisible search
text, so the script strips it first):

```bash
for side in top bottom; do
  kicad-cli pcb render --side $side --width 1600 --height 1100 --quality high \
    --background opaque -o sentinel-3d-$side.png sentinel.kicad_pcb
done
kicad-cli pcb export svg --mode-single --page-size-mode 2 --exclude-drawing-sheet \
  -l F.Cu,F.Silkscreen,Edge.Cuts -o /tmp/top.svg sentinel.kicad_pcb
kicad-cli pcb export svg --mode-single --page-size-mode 2 --exclude-drawing-sheet --mirror \
  -l B.Cu,B.Silkscreen,Edge.Cuts -o /tmp/bottom.svg sentinel.kicad_pcb
for side in top bottom; do
  perl -0pi -e 's/<text\b.*?<\/text>//gs' /tmp/$side.svg
  magick -density 400 -background white /tmp/$side.svg -flatten sentinel-pcb-$side.png
done
```

## Board layout

Seen from the top, USB end of the devkit at the bottom:

- **Devkit (U1/U2)**, left of centre. The antenna (the last ~6 mm past pin 1)
  sits over a notch in the top edge: inside the board outline, so the board
  protects it, but with no board or copper under it. The USB end faces open board, so
  the plug clears everything. U2 sits one pitch right of U1; both outlines are
  in silk (U1 solid, U2 dashed), cut off where they would cross the header rows.
- **DS18B20 pads (J5–J7)**, along the left edge. The cables come in from the
  left between pairs of 1.5 × 3.5 mm zip-tie slots, 5 mm apart. R1 is just
  below them.
- **OLED (J2)**, top of the right half, pins on top so the display reads upright.
- **OPT3001 (J4) and VEML7700 (J3)**, along the right edge, as far from the
  raised devkit as the board allows.
- **BME280 (J1)**, bottom edge, as far from the ESP32 module and its regulator
  as fits. An L-shaped slot cuts it off on the side facing the devkit, and
  there is no copper under its body.
- **R2/R3 (DNP) and C1**, between the OLED and the BME280.
- **H1–H4**, M3 (marked "M3" in silk), 5 mm in from each corner, with
  copper-free rings for the screw heads.

Breakout bodies are drawn at their caliper sizes in silk and F.Fab. The
generator keeps at least 2 mm between bodies and 1 mm between a body and
anything else.

## Design rules

Board Setup and `sentinel.kicad_dru` target JLCPCB/PCBWay standard 2-layer:
0.2 mm minimum track and clearance, 0.6/0.3 mm vias, 0.5 mm copper and holes
to the edge, 0.5 mm hole to hole, silk text at least 1 mm high and 0.15 mm thick.
Net class Default uses 0.3 mm tracks; Power (+3V3, GND) uses 0.5 mm. GND is
poured on both layers and stitched with vias on a 5 mm grid.

U1 and U2 overlap on purpose, since only one of them gets headers. One custom
rule in `sentinel.kicad_dru` exempts exactly that pair from the courtyard
check (`courtyard_clearance` min −100 mm when the two references are U1 and
U2). Nothing else is excluded, and DRC reports 0 violations at every severity.

## Nets

| Net | Pins |
| --- | --- |
| +3V3 | U1.3V3, U2.3V3, J1 VCC+CSB, J2 VCC, J3 VIN, J4 VCC, J5–J7 VDD, R1–R3 top, C1+ |
| GND | every devkit GND, J1 GND+SDO, J2/J3/J4 GND, J4 ADD, J5–J7 GND, C1− |
| SDA | GPIO21 on U1/U2, SDA on J1–J4, R2 |
| SCL | GPIO22 on U1/U2, SCL on J1–J4, R3 |
| ONEWIRE | GPIO4 on U1/U2, DQ on J5–J7, R1 |

All other devkit pins have no-connect flags, as do VEML7700 3Vo and OPT3001 INT.

Devkit pad numbering: pads 1..N run down the left row and N+1..2N down the
right row, antenna end up, viewed from the component side.

## BOM

| Ref | Qty | Part | Footprint |
| --- | --- | --- | --- |
| U1 | 1 | 2× 1x15 female header, 2.54 mm (for the 30-pin devkit; default) | `sentinel:ESP32_DevKit_30pin` |
| U2 | 1 | 2× 1x19 female header, 2.54 mm (for the 38-pin devkit, *instead of* U1) | `sentinel:ESP32_DevKit_38pin` |
| J1 | 1 | 1x6 through-hole pads; BME280 soldered directly | `PinHeader_1x06_P2.54mm_Vertical` |
| J2 | 1 | 1x4 through-hole pads; OLED soldered directly (unstable in a socket) | `PinHeader_1x04_P2.54mm_Vertical` |
| J3 | 1 | 1x5 through-hole pads; VEML7700 soldered directly | `PinHeader_1x05_P2.54mm_Vertical` |
| J4 | 1 | 1x6 through-hole pads; OPT3001 soldered directly | `PinHeader_1x06_P2.54mm_Vertical` |
| J5–J7 | 3 | Solder pads, DS18B20 probe cable (GND, DQ, VDD) | `SolderWire-0.25sqmm_1x03_P4.2mm_D0.65mm_OD1.7mm` |
| R1 | 1 | 4.7 kΩ, 1/4 W axial (1-Wire pull-up, required) | `R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal` |
| R2, R3 | 2 | 4.7 kΩ, 1/4 W axial (I²C pull-ups, DNP by default) | `R_Axial_DIN0207_L6.3mm_D2.5mm_P10.16mm_Horizontal` |
| C1 | 1 | 10 µF electrolytic, ≥6.3 V, 5 mm radial | `CP_Radial_D5.0mm_P2.00mm` |
| H1–H4 | 4 | M3 mounting hole | `MountingHole_3.2mm_M3` |

The devkit and sensor breakouts themselves are not on the BOM.

## Fabrication

`./make_fab.sh` checks DRC, then writes the Gerbers and drill files to
`fab/gerbers/` and zips them as `fab/sentinel-gerbers.zip` for upload. JLCPCB
settings: 2 layers, 1.6 mm, HASL (lead-free), 1 oz copper, any mask colour,
quantity 5. The zip-tie and BME280 slots are drawn in the outline (Edge.Cuts),
so they are routed with it; they need no extra option.
