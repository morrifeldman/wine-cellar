const { test, expect } = require('@playwright/test');
const { getAuthToken, repl, sql } = require('../dev/test_helpers.js');

// Closing a modal (tasting note, chat, stats, image zoom) and "Back to List"
// go Back when the app put the entry there, and otherwise stay in the app:
// a page opened from a link, a new tab or a reload has someone else's page
// (or nothing) behind it. Each test starts in a fresh tab, so its first
// page.goto is such a page load.

const TAG = 'ZZ E2E Nav';
let wineId;

const cleanUp = () => {
  sql(`delete from tasting_notes where wine_id in (select id from wines where name like '${TAG}%')`);
  sql(`delete from wines where name like '${TAG}%'`);
};

test.beforeAll(() => {
  cleanUp();
  wineId = Number(repl(`(:id (wine-cellar.db.api/create-wine
    {:name "${TAG}" :producer "Domaine E2E" :country "France"
     :region "Burgundy" :style "Red" :quantity 1}))`));
});

test.afterAll(cleanUp);

test.beforeEach(async ({ context }) => {
  await context.addCookies([{
    name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/',
  }]);
});

async function load(page, path) {
  await page.goto(path);
  await page.waitForLoadState('networkidle');
}

const notesBox = page => page.getByPlaceholder('Enter your tasting notes here...');
const path = page => new URL(page.url()).pathname + new URL(page.url()).search;

test('a tasting note opened by URL saves and stays on the wine', async ({ page }) => {
  await load(page, `/wine/${wineId}?note=new`);
  await notesBox(page).fill(`${TAG} saved`);
  await page.getByRole('button', { name: 'Add Note' }).click();
  await expect(notesBox(page)).toBeHidden();
  expect(path(page)).toBe(`/wine/${wineId}`);
  await expect(page.getByText(`${TAG} saved`)).toBeVisible();
  await expect.poll(() => sql(`select notes from tasting_notes where wine_id = ${wineId}`))
    .toContain(`${TAG} saved`);
});

test('a tasting note opened by URL cancels in place, asking first when typed in',
  async ({ page }) => {
    await load(page, `/wine/${wineId}?note=new`);
    await notesBox(page).fill('half a thought');
    // declining keeps the form and its text
    page.once('dialog', d => d.dismiss());
    await page.getByRole('button', { name: 'Cancel' }).click();
    await expect(notesBox(page)).toHaveValue('half a thought');
    // accepting closes it, still on the wine
    page.once('dialog', d => d.accept());
    await page.getByRole('button', { name: 'Cancel' }).click();
    await expect(notesBox(page)).toBeHidden();
    expect(path(page)).toBe(`/wine/${wineId}`);
  });

test('a tasting note opened in the app closes with Back, and Forward reopens it',
  async ({ page }) => {
    await load(page, `/wine/${wineId}`);
    await page.getByLabel('Add tasting note').click();
    await expect(notesBox(page)).toBeVisible();
    await page.getByRole('button', { name: 'Cancel' }).click();
    await expect(notesBox(page)).toBeHidden();
    expect(path(page)).toBe(`/wine/${wineId}`);
    await page.goForward();
    await expect(notesBox(page)).toBeVisible();
  });

test('the chat opened by URL closes in place', async ({ page }) => {
  await load(page, '/?chat=1');
  await expect(page.getByRole('dialog')).toBeVisible();
  await page.getByRole('button', { name: 'Close', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  expect(path(page)).toBe('/');
  await expect(page.getByPlaceholder('Search…')).toBeVisible();
});

test('stats opened by URL close in place', async ({ page }) => {
  await load(page, '/?stats=1');
  await expect(page.getByText('Collection Overview')).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(page.getByText('Collection Overview')).toBeHidden();
  expect(path(page)).toBe('/');
});

test('Back to List from a wine opened by URL goes to the list', async ({ page }) => {
  await load(page, `/wine/${wineId}`);
  await page.getByRole('button', { name: 'Back to List' }).click();
  await expect(page.getByPlaceholder('Search…')).toBeVisible();
  expect(path(page)).toBe('/');
});

test('Back to List from a wine opened in the app goes Back', async ({ page }) => {
  await load(page, '/');
  await page.getByPlaceholder('Search…').fill(TAG);
  await page.getByText(TAG, { exact: true }).click();
  await expect(page.getByRole('button', { name: 'Back to List' })).toBeVisible();
  await page.getByRole('button', { name: 'Back to List' }).click();
  await expect(page.getByPlaceholder('Search…')).toBeVisible();
  // Back, not a new entry: Forward returns to the wine
  await page.goForward();
  await expect(page.getByRole('button', { name: 'Back to List' })).toBeVisible();
});

test('browser Back from a typed note asks first', async ({ page }) => {
  await load(page, `/wine/${wineId}`);
  await page.getByLabel('Add tasting note').click();
  await notesBox(page).fill('half a thought');
  page.once('dialog', d => d.dismiss());
  await page.goBack();
  await expect(notesBox(page)).toHaveValue('half a thought');
  page.once('dialog', d => d.accept());
  await page.goBack();
  await expect(notesBox(page)).toBeHidden();
  expect(path(page)).toBe(`/wine/${wineId}`);
});
