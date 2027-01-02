const { test, expect } = require('@playwright/test');
const {
  getAuthToken, repl, sql, getIn, setIn, startRenderCount, renderCounts,
} = require('../dev/test_helpers.js');

// Every text field is controlled: its text lives in app-state (or a form's
// own ratom) and nothing reads it back out of the DOM. These check, per form,
// that typed text reaches what gets saved, that text the app puts in a field
// (Analyze Label, picking a message to edit, Clear Filters) shows up, and that
// a keystroke re-renders only the field being typed in (AGENTS.md, UI/UX).
//
// Keyboard-composition behaviour on phones is measured separately, by
// dev/perf/ime.js (see dev/perf/README.md).

const TAG = 'ZZ E2E';

// Components that re-rendered, by name, matching re
const rendered = (counts, re) => Object.keys(counts).filter(n => re.test(n));

let wineId;

test.beforeAll(() => {
  cleanUp();
  const made = repl(`(mapv #(:id (wine-cellar.db.api/create-wine
      {:name (str "${TAG} " %) :producer "Domaine E2E" :country "France"
       :region "Burgundy" :style "Red" :quantity 1}))
    ["Alpha" "Beta" "Gamma"])`);
  wineId = Number(made.match(/\d+/)[0]);
});

test.afterAll(() => cleanUp());

function cleanUp() {
  sql(`delete from tasting_notes where wine_id in
         (select id from wines where name like '${TAG}%' or producer like '${TAG}%')
       or wset_data::text like '%${TAG}%'`);
  sql(`delete from wines where name like '${TAG}%' or producer like '${TAG}%'`);
  sql(`delete from cocktail_recipes where name like '${TAG}%'`);
  sql(`delete from spirits where name like '${TAG}%'`);
  sql(`delete from ai_conversations where id in
         (select conversation_id from ai_conversation_messages where content like '${TAG}%')`);
}

test.beforeEach(async ({ context }) => {
  await context.addCookies([{
    name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/',
  }]);
});

async function open(page, path) {
  await page.goto(path);
  await page.waitForLoadState('networkidle');
}

test('add-wine form', async ({ page }) => {
  await open(page, '/add-wine');
  for (const [k, v] of [['country', 'France'], ['region', 'Burgundy'], ['style', 'Red']]) {
    await setIn(page, ['new-wine', k], v);
  }
  const suggest = page.getByRole('button', { name: /Suggest Drinking Window/ });
  await expect(suggest).toBeDisabled();

  // Typing reaches app-state at once (no blur needed) and re-renders only the
  // field; the form renders once more, when Suggest becomes ready
  const producer = page.getByLabel('Producer').first();
  await producer.click();
  await startRenderCount(page);
  await page.keyboard.type(`  ${TAG} Producer`, { delay: 30 });
  await page.waitForTimeout(300);
  const counts = await renderCounts(page);
  expect(counts['wines.form.wine_form'] || 0).toBeLessThanOrEqual(1);
  expect(await getIn(page, ['new-wine', 'producer'])).toBe(`  ${TAG} Producer`);
  await expect(suggest).toBeEnabled();

  // Text the app fills in (Analyze Label) shows, label moved out of the way
  await setIn(page, ['new-wine', 'name'], `${TAG} Cuvee`);
  const name = page.getByLabel('Name').first();
  await expect(name).toHaveValue(`${TAG} Cuvee`);
  await expect(page.locator('label', { hasText: /^Name$/ }).first())
    .toHaveClass(/MuiInputLabel-shrink/);

  // Location is checked when you leave the field, not while you type
  const location = page.getByLabel('Location');
  await location.fill('B');
  await expect(location).toHaveAttribute('aria-invalid', 'false');
  await name.click();
  await expect(location).toHaveAttribute('aria-invalid', 'true');
  await location.fill(' B3 ');
  await expect(location).toHaveAttribute('aria-invalid', 'false');

  await page.getByLabel('Drinking window notes').fill('Drink soon.');
  await page.getByLabel('Purchase notes').fill(' Gift from Ana ');
  await page.getByLabel(/Quantity/).fill('2');
  await page.getByRole('button', { name: 'Add Wine' }).click();

  // Saved trimmed
  await expect.poll(() => sql(`select producer, name, location, tasting_window_commentary
      from wines where producer like '${TAG}%'`))
    .toContain(`"${TAG} Producer"`);
  const saved = sql(`select producer, name, location, purchase_notes from wines where producer like '${TAG}%'`);
  expect(saved).toContain(`:name "${TAG} Cuvee"`);
  expect(saved).toContain(':location "B3"');
  expect(saved).toContain(':purchase_notes "Gift from Ana"');
});

test('purchase notes on a gift, with no shop or price', async ({ page }) => {
  await open(page, `/wine/${wineId}`);
  await page.getByText('Add purchase details').click();
  const notes = page.getByLabel('Notes', { exact: true });
  await notes.click();
  await startRenderCount(page);
  await page.keyboard.type('Gift from Ana', { delay: 20 });
  await page.waitForTimeout(300);
  expect(rendered(await renderCounts(page), /provenance/)).toEqual([]);
  await page.getByRole('button', { name: 'Save' }).click();

  await expect(page.getByText('Gift from Ana')).toBeVisible();
  await expect(page.getByText('Add purchase details')).toHaveCount(0);
  await expect.poll(() => sql(`select purchase_notes from wines where id = ${wineId}`))
    .toContain('"Gift from Ana"');
});

test('recipe form', async ({ page }) => {
  await open(page, '/bar/recipes');
  await setIn(page, ['bar', 'show-recipe-form?'], true);
  await page.getByLabel('Recipe Name').fill(`${TAG} Sour`);
  await page.getByLabel('Tags (comma-separated)').fill('sour, classic');
  const addRow = page.getByRole('button', { name: 'Add Ingredient' });
  await addRow.click(); await addRow.click(); await addRow.click();
  const ingredient = page.getByLabel('Ingredient', { exact: true });
  await expect(ingredient).toHaveCount(3);
  await ingredient.nth(0).fill('Rye');
  await page.getByLabel('Amount').nth(0).fill('2');
  await ingredient.nth(1).fill('DELETE ME');
  await ingredient.nth(2).fill('Lemon');
  await page.getByLabel('Amount').nth(2).fill('1');

  // Typing in a row re-renders neither the form nor the row
  await ingredient.nth(2).click();
  await page.keyboard.press('End');
  await startRenderCount(page);
  await page.keyboard.type(' juice', { delay: 30 });
  await page.waitForTimeout(300);
  expect(rendered(await renderCounts(page), /recipe_form$|ingredient_row$/)).toEqual([]);

  // Removing a row leaves the others' text where it was
  await page.locator('form .MuiIconButton-colorError').nth(1).click();
  await expect(ingredient).toHaveCount(2);
  await expect(ingredient.nth(1)).toHaveValue('Lemon juice');
  await expect(page.getByLabel('Amount').nth(1)).toHaveValue('1');

  await page.getByLabel('Instructions').fill('Shake.');
  await page.getByRole('button', { name: 'Add', exact: true }).click();
  await expect.poll(() => sql(`select name, tags::text, instructions, ingredients::text
      from cocktail_recipes where name like '${TAG}%'`)).toContain('Lemon juice');
  const saved = sql(`select tags::text, instructions, ingredients::text
      from cocktail_recipes where name = '${TAG} Sour'`);
  expect(saved).toContain('{sour,classic}');
  expect(saved).toContain('Shake.');
  expect(saved).not.toContain('DELETE ME');

  // Editing starts from the saved recipe and saves the change
  const id = sql(`select id from cocktail_recipes where name = '${TAG} Sour'`).match(/\d+/)[0];
  await open(page, `/bar/recipes/${id}`);
  await page.getByRole('button', { name: 'Edit', exact: true }).click();
  await expect(page.getByLabel('Tags (comma-separated)')).toHaveValue('sour, classic');
  await expect(page.getByLabel('Amount').nth(0)).toHaveValue('2');
  await page.getByLabel('Recipe Name').fill(`${TAG} Sour 2`);
  await page.getByRole('button', { name: 'Save', exact: true }).click();
  await expect.poll(() => sql(`select name from cocktail_recipes where id = ${id}`))
    .toContain(`${TAG} Sour 2`);
});

test('save-recipe dialog renames before saving', async ({ page }) => {
  await open(page, '/bar/recipes');
  await setIn(page, ['chat', 'save-recipe'], {
    'open?': true,
    recipes: [{ name: `${TAG} Suggested`, ingredients: [{ name: 'Gin', amount: '2', unit: 'oz' }] }],
  });
  const name = page.getByRole('dialog').getByLabel('Recipe Name');
  await expect(name).toHaveValue(`${TAG} Suggested`);
  await name.fill(`${TAG} Renamed`);
  await page.getByRole('button', { name: 'Save to Recipes' }).click();
  await expect.poll(() => sql(`select name from cocktail_recipes where name like '${TAG}%'`))
    .toContain(`${TAG} Renamed`);
});

// WSET sections are collapsed; the toggle is the button beside the heading.
async function expandSection(page, name) {
  await page.getByText(name, { exact: true })
    .locator('xpath=ancestor::div[contains(@class,"MuiGrid-container")][1]')
    .getByRole('button').click();
}

test('WSET boxes in a tasting note', async ({ page }) => {
  // Reagent warns when a ratom is read while it expands a lazy seq
  const lazyDerefs = [];
  page.on('console', m => { if (m.text().includes('lazy seq')) lazyDerefs.push(m.text()); });
  // Opened by clicking, as people do
  await open(page, `/wine/${wineId}`);
  await page.getByLabel('Add tasting note').click();
  const wset = page.getByLabel('WSET Structured Tasting');
  await wset.click();
  await expect(wset).toBeChecked();

  const observations = page.getByLabel('Other Observations');
  await observations.first().click();
  await startRenderCount(page);
  await page.keyboard.type(`${TAG} legs`, { delay: 30 });
  await page.waitForTimeout(300);
  expect(rendered(await renderCounts(page), /section$|tasting_note_form$/)).toEqual([]);

  // Picking a radio in the section keeps the section's text
  await page.getByRole('radio', { name: /hazy/i }).first().click();
  await expect(observations.first()).toHaveValue(`${TAG} legs`);

  await expandSection(page, 'NOSE');
  await observations.nth(1).fill(`${TAG} nose`);
  await expandSection(page, 'CONCLUSIONS');
  expect(lazyDerefs).toEqual([]);
  await page.getByLabel('Final Comments').fill(`${TAG} final`);
  await page.getByRole('button', { name: 'Add Note' }).click();

  const query = `select wset_data::text from tasting_notes where wine_id = ${wineId}`;
  await expect.poll(() => sql(query)).toContain(`${TAG} final`);
  const saved = sql(query);
  for (const text of [`${TAG} legs`, `${TAG} nose`, 'HAZY']) expect(saved).toContain(text);
});

test('blind tasting form', async ({ page }) => {
  await open(page, '/blind-tastings');
  await page.getByRole('button', { name: 'New Blind Tasting' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('Other Observations').first().click();
  await startRenderCount(page);
  await page.keyboard.type(`${TAG} blind`, { delay: 30 });
  await page.waitForTimeout(300);
  // nor the page behind the dialog
  expect(rendered(await renderCounts(page), /section$|dialog$|page$/)).toEqual([]);

  await dialog.getByLabel('Guessed Producer (optional)').fill(`${TAG} Guess`);
  await dialog.getByRole('button', { name: 'Save Blind Tasting' }).click();
  await expect.poll(() => sql(`select wset_data::text from tasting_notes
      where wine_id is null and wset_data::text like '%${TAG} blind%'`))
    .toContain(`${TAG} Guess`);

  // The next one starts empty
  await page.getByRole('button', { name: 'New Blind Tasting' }).click();
  await expect(dialog.getByLabel('Other Observations').first()).toHaveValue('');
  await expect(dialog.getByLabel('Guessed Producer (optional)')).toHaveValue('');
});

test('chat message box', async ({ page }) => {
  // No AI: the reply is stubbed
  await page.route('**/api/chat', r => r.fulfill({
    status: 200, contentType: 'application/json', body: JSON.stringify('A stubbed reply.'),
  }));
  await open(page, '/');
  // Opened in-app, as the button does
  await page.evaluate(() => wine_cellar.nav.open_modal_BANG_(cljs.core.keyword('chat')));
  const box = page.getByRole('dialog').locator('textarea[placeholder]');
  await box.click();
  // let the conversations finish loading before counting
  await page.waitForLoadState('networkidle');
  await page.waitForTimeout(500);
  await startRenderCount(page);
  await page.keyboard.type('Hello there', { delay: 30 });
  await page.waitForTimeout(300);
  expect(Object.keys(await renderCounts(page)).filter(n => n.startsWith('chat.')))
    .toEqual(['chat.input.message_field']);

  // The draft survives closing the chat
  await page.getByRole('button', { name: 'Close', exact: true }).click();
  await page.evaluate(() => wine_cellar.nav.open_modal_BANG_(cljs.core.keyword('chat')));
  await expect(box).toHaveValue('Hello there');

  // Enter sends and empties the box
  await box.fill(`${TAG} hello`);
  await page.keyboard.press('Enter');
  await expect(box).toHaveValue('');
  await expect(page.getByText(`${TAG} hello`)).toHaveCount(1);
  await expect(page.getByText('A stubbed reply.')).toHaveCount(1);

  // Picking a message to edit puts it in the box and focuses it
  await page.getByText(`${TAG} hello`).click();
  await expect(box).toHaveValue(`${TAG} hello`);
  await expect(box).toBeFocused();
  await page.getByRole('button', { name: 'Cancel Edit' }).click();
  await expect(box).toHaveValue('');

  // Editing and resending
  await page.getByText(`${TAG} hello`).click();
  await expect(box).toHaveValue(`${TAG} hello`);
  await page.keyboard.press('End');
  await page.keyboard.type(' again');
  await page.keyboard.press('Enter');
  await expect(page.getByText(`${TAG} hello again`)).toHaveCount(1);
  await expect(box).toHaveValue('');

  // New chat drops the draft
  await box.fill('leftover');
  await page.getByLabel('New chat').click();
  await expect(box).toHaveValue('');
});

test('wine list search', async ({ page }) => {
  await open(page, '/');
  const search = page.getByLabel('Search wines');
  const cards = page.locator('[aria-label="Select wine"]');
  await search.click();
  await page.keyboard.type(`${TAG} Beta`, { delay: 30 });
  // The list filters once typing pauses
  await expect(cards).toHaveCount(1);
  expect(await getIn(page, ['filters', 'search'])).toBe(`${TAG} Beta`);

  // Spaces around the term, which phone keyboards add, don't change the matches
  await search.fill(` ${TAG} Beta `);
  await expect.poll(() => getIn(page, ['filters', 'search'])).toBe(` ${TAG} Beta `);
  await expect(cards).toHaveCount(1);

  // A search cleared elsewhere (Clear Filters, the chat) empties the field
  await setIn(page, ['filters', 'search'], null);
  await expect(search).toHaveValue('');

  // The clear button empties the text, typed just now or already searched,
  // and leaves the other filters alone
  const clear = page.getByLabel('Clear search');
  await expect(clear).toHaveCount(0);
  await setIn(page, ['filters', 'price-range'], [1, 100000]);
  for (const settled of [true, false]) {
    await search.click();
    await page.keyboard.type(`${TAG} Beta`);
    if (settled) {
      await expect.poll(() => getIn(page, ['filters', 'search'])).toBe(`${TAG} Beta`);
    }
    await clear.click();
    await expect(search).toHaveValue('');
    await expect(search).toBeFocused();
    await expect(clear).toHaveCount(0);
    await page.waitForTimeout(400); // past the typing pause
    expect(await getIn(page, ['filters', 'search'])).toBe('');
    expect(await getIn(page, ['filters', 'price-range'])).toEqual([1, 100000]);
  }
});

test('other searches ignore spaces around the term too', async ({ page }) => {
  repl(`(do (wine-cellar.db.api/create-spirit! {:name "${TAG} Rum" :category "rum"})
            (wine-cellar.db.api/create-cocktail-recipe!
              {:name "${TAG} Punch" :ingredients [{:name "rum"}]}))`);
  for (const [path, label, name] of [
    ['/bar/spirits', 'Search spirits', 'Rum'],
    ['/bar/recipes', 'Search recipes', 'Punch'],
  ]) {
    await open(page, path);
    const search = page.getByLabel(label);
    const card = page.getByText(`${TAG} ${name}`).first();
    await search.fill('zz no such thing');
    await expect(card).toHaveCount(0);
    await search.fill(` ${TAG} ${name} `);
    await expect(card).toBeVisible();
  }

  // Linking a blind tasting to a wine
  await open(page, '/blind-tastings');
  await setIn(page, ['blind-tastings', 'show-link-dialog?'], true);
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('textbox').fill(`${TAG} Beta `);
  await expect(dialog.getByText(`${TAG} Beta`)).toBeVisible();
});
