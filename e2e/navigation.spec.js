const { test, expect } = require('@playwright/test');
const { getAuthToken, repl, setIn, sql } = require('../dev/test_helpers.js');

// Closing a modal (tasting note, chat, stats, image zoom) and "Back to List"
// go Back when the app put the entry there, and otherwise stay in the app:
// a page opened from a link, a new tab or a reload has someone else's page
// (or nothing) behind it. Each test starts in a fresh tab, so its first
// page.goto is such a page load. A recipe's ingredient links lead to other
// bar tabs, and Back from there returns to the recipe.

const TAG = 'ZZ E2E Nav';
let wineId, recipeId;

const cleanUp = () => {
  sql(`delete from tasting_notes where wine_id in (select id from wines where name like '${TAG}%')`);
  sql(`delete from wines where name like '${TAG}%'`);
  sql(`delete from cocktail_recipes where name like '${TAG}%'`);
  sql(`delete from spirits where name like '${TAG}%'`);
  sql(`delete from bar_inventory_items where name ilike '${TAG}%'`);
};

test.beforeAll(() => {
  cleanUp();
  const id = expr => Number(repl(`(:id ${expr})`));
  wineId = id(`(wine-cellar.db.api/create-wine
    {:name "${TAG}" :producer "Domaine E2E" :country "France"
     :region "Burgundy" :style "Red" :quantity 1})`);
  const spiritId = id(`(wine-cellar.db.api/create-spirit!
    {:name "${TAG} Rye" :category "whiskey" :quantity 1})`);
  const itemId = id(`(wine-cellar.db.api/create-bar-inventory-item!
    {:name "${TAG.toLowerCase()} syrup" :category "syrup" :have_it true})`);
  recipeId = id(`(wine-cellar.db.api/create-cocktail-recipe!
    {:name "${TAG} Sour"
     :ingredients [{:name "rye" :amount "2" :unit "oz"
                    :spirit {:category "whiskey" :spirit_id ${spiritId}}}
                   {:name "${TAG.toLowerCase()} syrup" :amount "1" :unit "oz"
                    :inventory_item_ids [${itemId}]}]})`);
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

test('on a phone, a new chat about the list opens on its filters', async ({ page }) => {
  await page.setViewportSize({ width: 411, height: 817 });
  await load(page, '/?chat=1');
  const filters = page.locator('#chat-filters');
  const send = page.locator('.MuiDialogContent-root button').last();
  // Past the delayed scroll that opens a conversation at its last message
  await page.waitForTimeout(1000);
  await expect(filters).toBeInViewport({ ratio: 1 });
  await expect(send).toBeInViewport({ ratio: 1 });

  await setIn(page, ['chat', 'messages'],
    [{ id: 1, text: 'hello', 'is-user': true }]);
  await page.locator('.MuiDialogContent-root')
    .evaluate(el => el.scrollTo(0, el.scrollHeight));
  await expect(filters).not.toBeInViewport({ ratio: 1 });
  await page.getByLabel('New chat').click();
  await expect(filters).toBeInViewport({ ratio: 1 });
});

test('the chat opened by URL closes in place', async ({ page }) => {
  await load(page, '/?chat=1');
  await expect(page.getByRole('dialog')).toBeVisible();
  await page.getByRole('button', { name: 'Close', exact: true }).click();
  await expect(page.getByRole('dialog')).toBeHidden();
  expect(path(page)).toBe('/');
  await expect(page.getByLabel('Search wines')).toBeVisible();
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
  await expect(page.getByLabel('Search wines')).toBeVisible();
  expect(path(page)).toBe('/');
});

test('Back to List from a wine opened in the app goes Back', async ({ page }) => {
  await load(page, '/');
  await page.getByLabel('Search wines').fill(TAG);
  await page.getByText(TAG, { exact: true }).click();
  await expect(page.getByRole('button', { name: 'Back to List' })).toBeVisible();
  await page.getByRole('button', { name: 'Back to List' }).click();
  await expect(page.getByLabel('Search wines')).toBeVisible();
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

// Each ingredient link, and the URL it opens
const ingredientLinks = {
  'a bottle chip': [page => page.getByRole('button', { name: `${TAG} Rye` }), /^\/bar\/spirits\/\d+$/],
  'a category chip': [page => page.getByRole('button', { name: 'Whiskey', exact: true }),
    /^\/bar\/spirits\?category=whiskey$/],
  'an ingredient line': [page => page.getByText(`1 oz ${TAG.toLowerCase()} syrup`), /^\/bar\/inventory\?highlight=\d+$/],
};

const recipeOpen = page => expect(page.getByText(`2 oz rye`)).toBeVisible();

for (const [link, [locate, opens]] of Object.entries(ingredientLinks)) {
  test(`Back from ${link} returns to the recipe`, async ({ page }) => {
    await load(page, '/bar');
    await page.getByText(`${TAG} Sour`).click();
    await recipeOpen(page);
    expect(path(page)).toBe(`/bar/recipes/${recipeId}`);
    await locate(page).click();
    await expect.poll(() => path(page)).toMatch(opens);
    await page.goBack();
    await recipeOpen(page);
    expect(path(page)).toBe(`/bar/recipes/${recipeId}`);
    // and one more Back closes it, still in the bar
    await page.goBack();
    expect(path(page)).toBe('/bar');
    await expect(page.getByText('2 oz rye')).toBeHidden();
  });
}

test('Back from an ingredient of a recipe opened by URL returns to the recipe',
  async ({ page }) => {
    await load(page, `/bar/recipes/${recipeId}`);
    await recipeOpen(page);
    await ingredientLinks['a bottle chip'][0](page).click();
    await expect.poll(() => path(page)).toMatch(ingredientLinks['a bottle chip'][1]);
    await page.goBack();
    await recipeOpen(page);
    expect(path(page)).toBe(`/bar/recipes/${recipeId}`);
  });
