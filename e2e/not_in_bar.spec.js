const { test, expect } = require('@playwright/test');
const { getAuthToken, repl, setIn, sql } = require('../dev/test_helpers.js');

// A recipe ingredient with no entry in the bar at all is "not in bar", which
// is different from one that has an entry but is out of stock. The recipe
// list can filter on it, and the recipe page offers to add what's absent.

const TAG = 'ZZ NotInBar';

function cleanUp() {
  sql(`delete from cocktail_recipes where name like '${TAG}%'`);
  sql(`delete from spirits where name like '${TAG}%'`);
  sql(`delete from bar_inventory_items where name like '${TAG}%'`);
}

const create = expr => Number(repl(`(:id ${expr})`));
const item = (name, haveIt) => create(`(wine-cellar.db.api/create-bar-inventory-item!
  {:name "${TAG} ${name}" :category "syrup" :have_it ${haveIt}})`);
const recipe = (name, ingredients) => create(`(wine-cellar.db.api/create-cocktail-recipe!
  {:name "${TAG} ${name}" :ingredients ${ingredients}})`);

let absentRecipe;

test.beforeAll(() => {
  cleanUp();
  item('Empty', false);
  const deleted = item('Deleted', true);
  sql(`delete from bar_inventory_items where id = ${deleted}`);
  recipe('OutOfStock', `[{:name "${TAG} Empty"}]`);
  recipe('Garnish', `[{:name "${TAG} sprig" :garnish true}]`);
  recipe('DeletedItem', `[{:name "house syrup" :inventory_item_ids [${deleted}]}]`);
  recipe('Style', `[{:name "tequila" :spirit {:category "tequila" :subcategory "${TAG}"}}]`);
  absentRecipe = recipe('Absent', `[{:name "${TAG} Empty"}
    {:name "${TAG} Liqueur" :spirit {:category "liqueur" :subcategory "${TAG}"}}]`);
});

test.afterAll(cleanUp);

test.beforeEach(async ({ context }) => {
  await context.addCookies([{
    name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/',
  }]);
});

test('the filter tells absent ingredients from out-of-stock ones', async ({ page }) => {
  await page.goto('/bar');
  const card = name => page.getByText(`${TAG} ${name}`, { exact: true });
  await expect(card('Absent')).toBeVisible();
  await expect(page.getByText(/^Not in bar: /)).toHaveCount(0);

  await page.getByRole('button', { name: 'All recipes' }).click();
  await page.getByRole('button', { name: 'Makeable' }).click();
  await page.getByRole('button', { name: 'Missing' }).click();
  await expect(page.getByRole('button', { name: 'Not in bar' })).toBeVisible();

  await expect(card('Absent')).toBeVisible();
  await expect(page.getByText(`Not in bar: ${TAG} Liqueur`, { exact: true })).toBeVisible();
  await expect(card('DeletedItem')).toBeVisible();
  await expect(page.getByText('Not in bar: house syrup', { exact: true })).toBeVisible();
  // A line that only says "tequila" still names the style it needs
  await expect(page.getByText(`Not in bar: ${TAG} tequila`, { exact: true })).toBeVisible();
  await expect(card('OutOfStock')).toHaveCount(0);
  await expect(card('Garnish')).toHaveCount(0);

  // Adding the absent spirit from the recipe satisfies it, and the recipe is
  // still open on the way back though it no longer passes the filter.
  await card('Absent').click();
  await expect(page.getByText(`Out of stock: ${TAG} Empty · Not in bar: ${TAG} Liqueur`))
    .toBeVisible();
  await page.getByTitle('Add to bar').click();
  await expect(page.getByLabel('Name')).toHaveValue(`${TAG} Liqueur`);
  await page.getByRole('button', { name: 'Add', exact: true }).click();
  await expect(page).toHaveURL(/\/bar\/spirits\/\d+$/);
  await page.goBack();
  await page.goBack();
  await expect(page).toHaveURL(new RegExp(`/bar/recipes/${absentRecipe}$`));
  await expect(page.getByText(`Out of stock: ${TAG} Empty`, { exact: true })).toBeVisible();

  // Changing the filter lets go of it
  await page.getByRole('button', { name: 'Not in bar', exact: true }).click();
  await expect(page).toHaveURL(/\/bar\/recipes$/);
});

test('a recipe saved from the chat opens with the filters cleared', async ({ page }) => {
  await page.goto('/bar');
  await expect(page.getByText(`${TAG} Absent`, { exact: true })).toBeVisible();
  for (const name of ['All recipes', 'Makeable', 'Missing'])
    await page.getByRole('button', { name, exact: true }).click();
  await expect(page.getByRole('button', { name: 'Not in bar', exact: true })).toBeVisible();

  await setIn(page, ['chat', 'save-recipe'], {
    'open?': true,
    recipes: [{ name: `${TAG} New`, ingredients: [{ name: `${TAG} sprig`, garnish: true }] }],
  });
  await page.getByRole('button', { name: 'Save to Recipes' }).click();
  await expect(page).toHaveURL(/\/bar\/recipes\/\d+$/);
  await expect(page.getByText('Ready to make')).toBeVisible();
  await expect(page.getByRole('button', { name: 'All recipes' })).toBeVisible();
});
