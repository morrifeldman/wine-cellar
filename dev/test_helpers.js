const { chromium } = require('playwright');
const { execSync, execFileSync } = require('child_process');
const path = require('path');

const PROJECT_ROOT = path.resolve(__dirname, '..');

function getAuthToken() {
  const raw = execSync(
    'bb scripts/repl_client.clj "(wine-cellar.auth.core/create-jwt-token {:email \\"test@example.com\\" :name \\"Test User\\"})"',
    { cwd: PROJECT_ROOT }
  ).toString().trim();
  // nREPL returns Clojure string representation with surrounding quotes
  return raw.startsWith('"') ? raw.slice(1, -1) : raw;
}

async function makePageWithAuth({ headless = false, width = 1280, height = 800 } = {}) {
  const token = getAuthToken();
  // Crostini gives Chromium a small /dev/shm and no GPU; without these
  // flags headless tabs crash ("Target crashed").
  const browser = await chromium.launch({
    headless,
    args: ['--disable-dev-shm-usage', '--disable-gpu'],
    // Cloud sessions ship a Chromium that doesn't match the pinned
    // Playwright's expected build; point at it instead of downloading one.
    executablePath: process.env.CHROMIUM_PATH || undefined,
  });
  const context = await browser.newContext({ viewport: { width, height }, hasTouch: false });
  await context.addCookies([{ name: 'auth-token', value: token, domain: 'localhost', path: '/' }]);
  const page = await context.newPage();
  await page.addInitScript(() =>
    Object.defineProperty(navigator, 'maxTouchPoints', { get: () => 0 })
  );
  page.on('console', msg => { if (msg.type() === 'error') console.log('CONSOLE ERROR:', msg.text()); });
  page.on('pageerror', err => console.log('PAGE ERROR:', err.message));
  return { browser, page };
}

async function gotoApp(page, path = '/') {
  await page.goto(`http://localhost:8080${path}`);
  await page.waitForLoadState('networkidle');
}

// Use instead of waitForURL for SPA pushState navigation
async function waitForPath(page, pathname, timeout = 5000) {
  await page.waitForFunction(
    p => window.location.pathname === p,
    pathname,
    { timeout }
  );
}

// Evaluate a Clojure expression in the backend REPL and return what it
// prints. The client prints nothing when the expression throws, so wrap
// anything that can fail in (try ... (catch Throwable e (str e))).
function repl(expr) {
  return execFileSync('bb', ['scripts/repl_client.clj', expr], { cwd: PROJECT_ROOT })
    .toString().trim();
}

// Run one SQL statement against the dev database; returns the REPL's printout
function sql(query, ...params) {
  const args = [query, ...params].map(a => JSON.stringify(a)).join(' ');
  return repl(`(next.jdbc/execute! wine-cellar.db.connection/ds [${args}])`);
}

// White-box access to app-state (dev build). path is an array of key names,
// e.g. ['new-wine', 'name']; values go through js->clj with keyword keys.
async function getIn(page, path) {
  return page.evaluate(path => {
    const p = cljs.core.PersistentVector.fromArray(path.map(k => cljs.core.keyword(k)), true);
    return cljs.core.clj__GT_js(cljs.core.get_in(cljs.core.deref(wine_cellar.core.app_state), p));
  }, path);
}

async function setIn(page, path, value) {
  await page.evaluate(([path, value]) => {
    const kw = cljs.core.keyword;
    const p = cljs.core.PersistentVector.fromArray(path.map(k => kw(k)), true);
    const v = cljs.core.js__GT_clj(value, kw('keywordize-keys'), true);
    cljs.core.swap_BANG_.call(null, wine_cellar.core.app_state, cljs.core.assoc_in, p, v);
  }, [path, value]);
}

// Count Reagent renders per component from now on (dev build: a component's
// name is its namespaced fn, e.g. "wines.form.wine_form"). Read the counts
// with renderCounts after the interaction; Reagent renders on the next
// animation frame, so wait a little first.
async function startRenderCount(page) {
  await page.evaluate(() => {
    const ns = reagent.impl.component;
    window.__renderCountOrig = window.__renderCountOrig || ns.do_render;
    const orig = window.__renderCountOrig;
    window.__renders = {};
    ns.do_render = function (c) {
      const name = ((c.constructor && c.constructor.displayName) || '?')
        .replace('wine_cellar.views.', '');
      window.__renders[name] = (window.__renders[name] || 0) + 1;
      return orig.apply(this, arguments);
    };
  });
}

async function renderCounts(page) {
  return page.evaluate(() => window.__renders || {});
}

module.exports = {
  getAuthToken, makePageWithAuth, gotoApp, waitForPath,
  repl, sql, getIn, setIn, startRenderCount, renderCounts,
};
