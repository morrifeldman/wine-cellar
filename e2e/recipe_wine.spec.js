const { test, expect } = require('@playwright/test');
const { getAuthToken, repl, sql } = require('../dev/test_helpers.js');

// Wine in a recipe comes from the cellar, not the bar: it never counts as
// missing, and the recipe says what the cellar has and links to it. The app
// tells wine by the ingredient's name, so recipes here use plain names; the
// orange and dessert styles are the ones least likely to be in the dev data.

const TAG = 'ZZ RecipeWine';

function cleanUp() {
  sql(`delete from cocktail_recipes where name like '${TAG}%'`);
  sql(`delete from spirits where name like '${TAG}%'`);
  sql(`delete from wines where name like '${TAG}%'`);
}

const create = expr => Number(repl(`(:id ${expr})`));
const recipe = (name, ingredients) => create(`(wine-cellar.db.api/create-cocktail-recipe!
  {:name "${TAG} ${name}" :ingredients ${ingredients}})`);
const wine = (style, quantity) => create(`(wine-cellar.db.api/create-wine
  {:name "${TAG} ${style}" :producer "Domaine ${style}" :country "France"
   :region "Jura" :style "${style}" :quantity ${quantity}})`);

let stocked, none, sherry;

test.beforeAll(() => {
  cleanUp();
  wine('Orange', 2);
  wine('Red', 1);
  const bottle = create(`(wine-cellar.db.api/create-spirit!
    {:name "${TAG} Fino" :category "other" :subcategory "${TAG}" :quantity 1})`);
  stocked = recipe('Stocked', `[{:name "skin-contact wine"
    :spirit {:category "other" :subcategory "Orange Wine"}}]`);
  none = recipe('None', '[{:name "ice wine"}]');
  sherry = recipe('Sherry', `[{:name "fino sherry"
    :spirit {:category "other" :subcategory "${TAG}" :spirit_id ${bottle}}}]`);
});

test.afterAll(cleanUp);

test.beforeEach(async ({ context }) => {
  await context.addCookies([{
    name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/',
  }]);
});

test('wine never puts a recipe in the missing filters', async ({ page }) => {
  await page.goto('/bar');
  const cards = page.getByText(new RegExp(`^${TAG} `));
  await expect(cards).toHaveCount(3);
  await page.getByRole('button', { name: 'All recipes' }).click();
  await expect(cards).toHaveCount(3);
  await page.getByRole('button', { name: 'Makeable' }).click();
  await expect(cards).toHaveCount(0);
  await page.getByRole('button', { name: 'Missing' }).click();
  await expect(page.getByRole('button', { name: 'Not in bar' })).toBeVisible();
  await expect(cards).toHaveCount(0);
});

test('the recipe shows what the cellar has, and links to it', async ({ page }) => {
  await page.goto(`/bar/recipes/${stocked}`);
  await expect(page.getByText('Ready to make')).toBeVisible();
  await expect(page.getByText('none on hand')).toHaveCount(0);
  await page.getByRole('button', { name: /^Orange · \d+ in cellar$/ }).click();
  await expect(page).toHaveURL(/:8080\/$/);
  await expect(page.getByText('Domaine Orange')).toBeVisible();
  await expect(page.getByText('Domaine Red')).toHaveCount(0);
  await page.goBack();
  await expect(page).toHaveURL(new RegExp(`/bar/recipes/${stocked}$`));
});

test('wine the cellar lacks gets a soft note', async ({ page }) => {
  test.skip(/:n [1-9]/.test(sql("select count(*) as n from wines where style = 'Dessert' and quantity > 0")),
    'the dev cellar has dessert wine');
  await page.goto(`/bar/recipes/${none}`);
  await expect(page.getByText('Dessert · none in cellar')).toBeVisible();
  await expect(page.getByText('Ready to make')).toBeVisible();
  await expect(page.getByText('no wine: ice wine')).toBeVisible();
});

test('wine kept in the bar uses the bar entry', async ({ page }) => {
  await page.goto(`/bar/recipes/${sherry}`);
  await expect(page.getByRole('button', { name: `${TAG} Fino` })).toBeVisible();
  await expect(page.getByText(/in cellar$/)).toHaveCount(0);
});
