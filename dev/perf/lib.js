// Shared setup for the dev/perf tools: a logged-in phone-sized browser
// against the dev stack, and the seeded wine's id.
const fs = require('fs');
const path = require('path');
const { chromium, devices } = require('playwright');
const { getAuthToken } = require('../test_helpers.js');

const APP = 'http://localhost:8080';

function seededWineId() {
  const file = path.join(__dirname, '.wine-id');
  if (!fs.existsSync(file)) {
    console.error('No seeded data: run dev/perf/seed.sh first');
    process.exit(1);
  }
  return fs.readFileSync(file, 'utf8').trim();
}

async function launch() {
  return chromium.launch({
    args: ['--disable-dev-shm-usage', '--disable-gpu'],
    executablePath: process.env.CHROMIUM_PATH || undefined,
  });
}

// A Pixel 7 (touch, mobile viewport), logged in as the dev test user
async function phoneContext(browser, token = getAuthToken()) {
  const ctx = await browser.newContext({ ...devices['Pixel 7'] });
  await ctx.addCookies([{ name: 'auth-token', value: token, domain: 'localhost', path: '/' }]);
  return ctx;
}

// Slow the page's CPU down by rate (6 is roughly a mid-range Android phone)
async function throttle(page, rate) {
  const cdp = await page.context().newCDPSession(page);
  await cdp.send('Emulation.setCPUThrottlingRate', { rate });
  return cdp;
}

module.exports = { APP, seededWineId, launch, phoneContext, throttle };
