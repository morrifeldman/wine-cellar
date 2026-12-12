#!/usr/bin/env bash
# Gerbers and drill files for JLCPCB (or any standard 2-layer fab), zipped for
# upload as fab/sentinel-gerbers.zip.
set -euo pipefail
cd "$(dirname "$0")"
rm -rf fab && mkdir -p fab/gerbers
kicad-cli pcb drc --schematic-parity --severity-error --exit-code-violations \
  -o fab/drc.rpt sentinel.kicad_pcb
kicad-cli pcb export gerbers --subtract-soldermask --ev \
  -l F.Cu,B.Cu,F.Mask,B.Mask,F.Silkscreen,B.Silkscreen,Edge.Cuts \
  -o fab/gerbers sentinel.kicad_pcb
kicad-cli pcb export drill --excellon-separate-th --excellon-units mm \
  --excellon-oval-format alternate -o fab/gerbers/ sentinel.kicad_pcb
(cd fab/gerbers && zip -q ../sentinel-gerbers.zip ./*)
ls fab/gerbers
