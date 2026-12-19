// Types into text fields the way an Android keyboard (Gboard) does, and
// reports whether the app fought the keyboard.
//
// A phone keyboard doesn't send keystrokes: it composes a word (the
// underlined text it offers suggestions for) and commits it at the space.
// Chrome's DevTools protocol can do the same (Input.imeSetComposition, then
// Input.insertText). If the app writes the field's .value while a word is
// being composed, the keyboard drops and restarts the composition: on a phone
// that is lag, reset suggestions and doubled letters ("tththe ququick").
//
// For each field this prints:
//   writes to field   programmatic writes to the focused field's .value while
//                     typing; "mid-composition" ones are the harmful kind
//   event p50/p90     how long the browser took to handle input events
//   result            whether the field ends up with exactly the typed text
//
// Usage (dev stack up, data seeded with dev/perf/seed.sh):
//   node dev/perf/ime.js [cpu-throttle=6] [ms-per-letter=110] [name filter...]
//   node dev/perf/ime.js 6 110 chat search      only fields whose name matches
const { setIn } = require('../test_helpers.js');
const { APP, seededWineId, launch, phoneContext, throttle } = require('./lib.js');

const THROTTLE = Number(process.argv[2] || 6);
const DELAY = Number(process.argv[3] || 110);
const ONLY = process.argv.slice(4);
const WORDS = 'the quick brown fox jumps over a lazy dog'.split(' ');
const wid = seededWineId();

async function open(page, path) {
  await page.goto(APP + path);
  await page.waitForLoadState('networkidle');
}

// Each returns the focused field, with the caret where typing should go
const fields = {
  'wine name, inline editor': async page => {
    await open(page, '/wine/' + wid);
    await page.getByText('ZZ Cuvee 0', { exact: true }).click();
    const f = page.locator('input:focus'); await f.waitFor();
    await page.keyboard.press('End'); return f;
  },
  'AI summary, inline editor': async page => {
    await open(page, '/wine/' + wid);
    await page.getByText(/^Lovely dark fruit/).click();
    const f = page.locator('textarea:focus'); await f.waitFor();
    await page.keyboard.press('Control+End'); return f;
  },
  'appellation, inline autocomplete': async page => {
    await open(page, '/wine/' + wid);
    await page.getByText('Add Appellation', { exact: true }).click();
    const f = page.locator('input:focus'); await f.waitFor(); return f;
  },
  'tasting note': async page => {
    await open(page, '/wine/' + wid);
    await page.getByLabel('Add tasting note').click();
    const f = page.getByPlaceholder('Enter your tasting notes here...');
    await f.waitFor(); await f.click(); return f;
  },
  'WSET observations': async page => {
    await open(page, '/wine/' + wid);
    await page.getByLabel('Add tasting note').click(); await page.waitForTimeout(800);
    await page.getByLabel('WSET Structured Tasting').click(); await page.waitForTimeout(500);
    const f = page.getByLabel('Other Observations').first(); await f.click(); return f;
  },
  'add-wine producer': async page => {
    await open(page, '/add-wine');
    const f = page.getByLabel('Producer').first(); await f.click(); return f;
  },
  'add-wine drinking window notes': async page => {
    await open(page, '/add-wine');
    const f = page.getByLabel('Drinking window notes'); await f.click(); return f;
  },
  'recipe name': async page => {
    await open(page, '/bar/recipes');
    await setIn(page, ['bar', 'show-recipe-form?'], true);
    const f = page.getByLabel('Recipe Name'); await f.click(); return f;
  },
  'chat message box': async page => {
    await open(page, '/');
    await page.evaluate(() => wine_cellar.nav.open_modal_BANG_(cljs.core.keyword('chat')));
    await page.waitForTimeout(1000);
    const f = page.getByRole('dialog').locator('textarea[placeholder]'); await f.click(); return f;
  },
  'wine list search': async page => {
    await open(page, '/');
    const f = page.getByPlaceholder('Search…'); await f.click(); return f;
  },
};

// Installed before the app loads: counts writes to a focused field's .value
function watchWrites() {
  window.__w = { on: false, composing: false, all: 0, during: 0, changed: 0 };
  document.addEventListener('compositionstart', () => (window.__w.composing = true), true);
  document.addEventListener('compositionend', () => (window.__w.composing = false), true);
  for (const P of [HTMLInputElement.prototype, HTMLTextAreaElement.prototype]) {
    const d = Object.getOwnPropertyDescriptor(P, 'value');
    Object.defineProperty(P, 'value', {
      ...d,
      set(v) {
        if (window.__w.on && this === document.activeElement) {
          window.__w.all++;
          if (window.__w.composing) window.__w.during++;
          if (v !== d.get.call(this)) window.__w.changed++;
        }
        return d.set.call(this, v);
      },
    });
  }
}

const pct = (sorted, p) => Math.round(sorted[Math.floor(sorted.length * p)] || 0);

(async () => {
  const browser = await launch();
  let failed = false;
  for (const [name, setup] of Object.entries(fields)) {
    if (ONLY.length && !ONLY.some(o => name.includes(o))) continue;
    const ctx = await phoneContext(browser);
    const page = await ctx.newPage();
    await page.addInitScript(watchWrites);
    const field = await setup(page);
    const before = await field.inputValue();
    const cdp = await throttle(page, THROTTLE);
    await page.evaluate(() => {
      window.__w.on = true; window.__ev = [];
      new PerformanceObserver(l => l.getEntries().forEach(e => window.__ev.push(e.duration)))
        .observe({ type: 'event', durationThreshold: 16 });
    });
    let expected = '';
    for (const word of WORDS) {
      for (let i = 1; i <= word.length; i++) {
        await cdp.send('Input.imeSetComposition',
          { text: word.slice(0, i), selectionStart: i, selectionEnd: i });
        await page.waitForTimeout(DELAY);
      }
      await cdp.send('Input.insertText', { text: word }); // commit the word
      await cdp.send('Input.insertText', { text: ' ' });
      await page.waitForTimeout(DELAY);
      expected += word + ' ';
    }
    await page.waitForTimeout(1500);
    await cdp.send('Emulation.setCPUThrottlingRate', { rate: 1 });
    const w = await page.evaluate(() => window.__w);
    const ev = (await page.evaluate(() => window.__ev)).sort((a, b) => a - b);
    const after = await field.inputValue();
    const typed = after.startsWith(before) ? after.slice(before.length) : after;
    const intact = typed === expected;
    failed = failed || !intact || w.during > 0;
    console.log(`${name}\n  writes to field: ${w.all} (mid-composition ${w.during}, ` +
      `changed text ${w.changed})  event p50 ${pct(ev, 0.5)}ms p90 ${pct(ev, 0.9)}ms` +
      `\n  result ${intact ? 'intact' : 'WRONG: ' + JSON.stringify(typed)}`);
    await ctx.close();
  }
  await browser.close();
  process.exit(failed ? 1 : 0);
})();
