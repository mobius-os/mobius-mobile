#!/usr/bin/env bash
# Copies the home-screen widget contract from a checkout of the platform repo (mobius-os/mobius,
# backend/app/widgets/) into the app, then regenerates the test fixtures from it.
#
# Usage: scripts/update-widget-runtime.sh <path to the mobius-os/mobius checkout>
#
# - runtime.js and spec-v1.schema.json go to shared/src/commonMain/composeResources/files/widgets/,
#   where the app reads the runtime from (Res.readBytes). The phone runs this exact file.
# - The example specs go to shared/src/androidHostTest/resources/widgets/examples/.
# - Render trees of each example at each size, and after a few taps, go to
#   shared/src/androidHostTest/resources/widgets/trees/, made by the platform's own cli.js (needs
#   node). WidgetFixturesTest checks the app's tree parser takes every one of them.
#
# Commit the copies and fixtures together, so the app always matches one version of the contract.
set -euo pipefail

PLATFORM="${1:?usage: $0 <path to the mobius-os/mobius checkout>}"
SOURCE="$PLATFORM/backend/app/widgets"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
FILES="$ROOT/shared/src/commonMain/composeResources/files/widgets"
EXAMPLES="$ROOT/shared/src/androidHostTest/resources/widgets/examples"
TREES="$ROOT/shared/src/androidHostTest/resources/widgets/trees"

cp "$SOURCE/runtime.js" "$SOURCE/spec-v1.schema.json" "$FILES/"
rm -rf "$EXAMPLES" "$TREES"
mkdir -p "$EXAMPLES" "$TREES"
cp "$SOURCE"/examples/*.json "$EXAMPLES/"

# One scenario per fixture: the view at each size, plus a tap or a later time for each example.
node - "$SOURCE/cli.js" "$EXAMPLES" "$TREES" <<'SCRIPT'
const fs = require('node:fs')
const path = require('node:path')
const [cliPath, examples, trees] = process.argv.slice(2)
const { runScenario } = require(cliPath)
const SIZES = ['small', 'medium', 'large']
// A fixed time and zone, so the fixtures don't change from run to run: 16 December 2026, 09:30
// UTC, an hour east of UTC. Steps carry the scenario's ctx over, changing what they name.
const CTX = { now: Date.UTC(2026, 11, 16, 9, 30), tzOffset: 60, seed: 1 }
// The last step of each scenario is the fixture. The tap is a button label or a grid cell (rNcM).
const EXTRA = {
  'minesweeper': [['large', 'dig', [{ tap: 'r3c3' }]], ['large', 'flag-mode', [{ tap: '⛏ Dig' }]]],
  'tic-tac-toe': [['large', 'move', [{ tap: 'r1c1' }]], ['small', 'move', [{ tap: 'r0c0' }]]],
  'habit-streak': [['small', 'done', [{ tap: 'Done today' }]], ['medium', 'done', [{ tap: 'Done today' }]]],
  // 31 December 2026, 12:00 UTC: the last day, so the live timer shows.
  'new-year-countdown': [['small', 'last-day', [{ ctx: { now: Date.UTC(2026, 11, 31, 12) } }]]],
}
for (const file of fs.readdirSync(examples).filter(f => f.endsWith('.json')).sort()) {
  const spec = JSON.parse(fs.readFileSync(path.join(examples, file), 'utf8'))
  const scenarios = SIZES.map(size => [size, null, []]).concat(EXTRA[spec.id] || [])
  for (const [size, name, steps] of scenarios) {
    const { results } = runScenario({ spec, ctx: { ...CTX, size }, steps: [{ ctx: { size } }, ...steps] })
    const last = { ...results[results.length - 1] }
    if (last.note) throw new Error(`${spec.id} ${size} ${name}: ${last.note}`)
    delete last.step
    delete last.now
    const out = path.join(trees, `${spec.id}-${size}${name ? `-${name}` : ''}.json`)
    fs.writeFileSync(out, JSON.stringify(last, null, 2) + '\n')
  }
}
SCRIPT
echo "Updated $FILES, $EXAMPLES and $TREES"
