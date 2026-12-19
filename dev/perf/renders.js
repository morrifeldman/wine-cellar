// Counts Reagent renders for one interaction, to find views that re-render
// more than they should (typically by reading more of app-state than they
// use; see "Reading app-state in views" in AGENTS.md).
//
// Usage (dev stack up, data seeded with dev/perf/seed.sh):
//   node dev/perf/renders.js <path> type  <field> [text] [-v]
//   node dev/perf/renders.js <path> click <element> [-v]
// <path> may contain WINE, replaced by the seeded wine's id. <field> and
// <element> are label=..., ph=... (placeholder) or css=.... -v lists the
// components that rendered.
//
//   node dev/perf/renders.js /bar/recipes type "label=Search recipes" -v
//   node dev/perf/renders.js / click 'css=[aria-label="Select wine"] >> nth=2'
//   node dev/perf/renders.js "/wine/WINE?note=new" type css=textarea
const { startRenderCount, renderCounts } = require('../test_helpers.js');
const { APP, seededWineId, launch, phoneContext } = require('./lib.js');

const args = process.argv.slice(2);
const verbose = args.includes('-v');
const [path, action, spec, text = 'hello'] = args.filter(a => a !== '-v');
if (!path || !['type', 'click'].includes(action) || !spec) {
  console.error('usage: node dev/perf/renders.js <path> type|click <label=..|ph=..|css=..> [text] [-v]');
  process.exit(2);
}

(async () => {
  const browser = await launch();
  const page = await (await phoneContext(browser)).newPage();
  page.on('pageerror', e => console.log('PAGE ERROR', e.message));
  const url = APP + (path.includes('WINE') ? path.replace('WINE', seededWineId()) : path);
  await page.goto(url);
  await page.waitForLoadState('networkidle');
  const kind = spec.slice(0, spec.indexOf('='));
  const val = spec.slice(spec.indexOf('=') + 1);
  const target = kind === 'label' ? page.getByLabel(val).first()
    : kind === 'ph' ? page.getByPlaceholder(val).first()
      : page.locator(val).first();
  await target.waitFor();
  if (action === 'type') await target.click();
  await page.waitForTimeout(500);
  await startRenderCount(page);
  if (action === 'type') await page.keyboard.type(text, { delay: 150 });
  else await target.click();
  await page.waitForTimeout(800);
  const rows = Object.entries(await renderCounts(page)).sort((a, b) => b[1] - a[1]);
  const total = rows.reduce((s, [, n]) => s + n, 0);
  const perKey = action === 'type' ? ` (${(total / text.length).toFixed(0)} a keystroke)` : '';
  console.log(`${total} renders across ${rows.length} components${perKey}`);
  if (verbose) rows.forEach(([name, n]) => console.log(String(n).padStart(5), name));
  await browser.close();
})();
