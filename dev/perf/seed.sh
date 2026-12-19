#!/bin/bash
# Seed the dev database with the perf data set (200 wines, 40 recipes, 40
# spirits, 8 long chat conversations; see scripts/wine_cellar/scripts/perf_seed.clj)
# and write the id of the wine with tasting notes to dev/perf/.wine-id.
#   dev/perf/seed.sh         seed (replacing an earlier seed)
#   dev/perf/seed.sh clean   delete it all
set -euo pipefail
cd "$(dirname "$0")/../.."
LOAD='(load-file "scripts/wine_cellar/scripts/perf_seed.clj")'
fn=seed!
[ "${1:-}" = clean ] && fn=clean!
# the client prints any error and fails, which stops the script
out=$(bb scripts/repl_client.clj "(do $LOAD (wine-cellar.scripts.perf-seed/$fn))")
if [ "$fn" = seed! ]; then
  echo "$out" > dev/perf/.wine-id
  echo "seeded; wine with tasting notes: $out (saved to dev/perf/.wine-id)"
else
  rm -f dev/perf/.wine-id
  echo "cleaned"
fi
