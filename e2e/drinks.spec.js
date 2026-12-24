const { test, expect } = require('@playwright/test');
const { getAuthToken, repl, sql } = require('../dev/test_helpers.js');

// Every way of using up a bottle opens a dialog that asks for the day, since
// drinks are often logged the morning after.

const NAME = 'ZZ E2E Drinks';
const iso = daysAgo => {
  const d = new Date();
  d.setDate(d.getDate() - daysAgo);
  const pad = n => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
};
const cleanUp = () => sql(`delete from wines where name = '${NAME}'`);
let wineId;

test.beforeAll(() => {
  cleanUp();
  wineId = Number(repl(`(:id (wine-cellar.db.api/create-wine
    {:name "${NAME}" :producer "Domaine E2E" :country "France"
     :region "Loire" :style "White" :quantity 6}))`));
});
test.afterAll(cleanUp);

test('drinks, pours, finishes and gifts are dated in their dialogs', async ({ page }) => {
  await page.context().addCookies([
    { name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/' }]);
  await page.goto(`/wine/${wineId}`);
  const pick = async name => {
    await page.getByLabel('Bottle actions').locator('button').click();
    await page.getByRole('menuitem', { name, exact: true }).click();
  };
  const dialog = page.getByRole('dialog');
  const save = async name => {
    const sent = page.waitForRequest(r =>
      r.method() === 'POST' && r.url().includes(`/by-id/${wineId}/`));
    await dialog.getByRole('button', { name, exact: true }).click();
    const request = await sent;
    expect((await request.response()).status()).toBe(200);
    await expect(dialog).toBeHidden();
    return request.postDataJSON();
  };

  await pick('Drink');
  await expect(dialog.getByLabel('Date')).toHaveValue(iso(0));
  await dialog.getByRole('button', { name: 'Yesterday' }).click();
  await expect(dialog.getByLabel('Date')).toHaveValue(iso(1));
  await dialog.getByLabel('Notes (optional)').fill('with fish');
  expect(await save('Drink')).toEqual(
    { adjustment: -1, reason: 'drunk', notes: 'with fish', occurred_at: iso(1) });

  await pick('Coravin pour');
  await dialog.getByRole('button', { name: 'Yesterday' }).click();
  expect(await save('Pour')).toEqual({ oz: 2, occurred_at: iso(1) });

  await pick('Finish bottle (Coravin)');
  await dialog.getByLabel('Date').fill(iso(2));
  expect(await save('Finish')).toEqual({ occurred_at: iso(2) });

  await pick('Gift');
  await dialog.getByLabel('Who is this for?').fill('Sam');
  expect(await save('Gift')).toEqual(
    { adjustment: -1, reason: 'gift', notes: 'Recipient: Sam', occurred_at: iso(0) });

  // the same dialog from the open-bottle section
  await pick('Coravin pour');
  await save('Pour');
  await page.getByRole('button', { name: 'Finish bottle' }).click();
  await save('Finish');

  // and for a bottle already out of the cellar
  await pick('Take out of cellar');
  await dialog.getByLabel('Bottles').fill('3');
  await expect(dialog.getByRole('button', { name: 'Take out' })).toBeDisabled();
  await dialog.getByLabel('Bottles').fill('2');
  expect(await save('Take out')).toEqual({ adjustment: 2 });
  await expect(page.getByText('2 out of the cellar')).toBeVisible();

  // both go back, from the page's button and then from the menu
  const outAgain = async () => {
    await pick('Take out of cellar');
    await dialog.getByLabel('Bottles').fill('2');
    await save('Take out');
    await expect(page.getByText('2 out of the cellar')).toBeVisible();
  };
  await page.getByRole('button', { name: 'Back to cellar' }).click();
  await dialog.getByLabel('Bottles').fill('3');
  await expect(dialog.getByRole('button', { name: 'Put back' })).toBeDisabled();
  await dialog.getByLabel('Bottles').fill('2');
  expect(await save('Put back')).toEqual({ adjustment: -2 });
  await expect(page.getByText('out of the cellar')).toBeHidden();
  await outAgain();
  await pick('Back to cellar');
  await dialog.getByLabel('Bottles').fill('2');
  expect(await save('Put back')).toEqual({ adjustment: -2 });
  await outAgain();
  await page.getByRole('button', { name: 'Drink', exact: true }).click();
  await dialog.getByRole('button', { name: 'Yesterday' }).click();
  expect((await save('Drink')).occurred_at).toBe(iso(1));

  // with one bottle in the cellar there is no number to ask for
  await page.getByRole('button', { name: 'Back to cellar' }).click();
  await expect(page.getByText('out of the cellar')).toBeHidden();
  await pick('Take out of cellar');
  await expect(page.getByText('1 out of the cellar')).toBeVisible();
  await expect(dialog).toBeHidden();
});
