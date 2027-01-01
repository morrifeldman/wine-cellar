const { test, expect } = require('@playwright/test');
const { getAuthToken, sql, repl } = require('../dev/test_helpers.js');

// Conversations open at their latest message (or at the match, when they were
// searched for), and an arrow offers the way back down from further up.

const TAG = 'ZZ ChatScroll';
const cleanUp = () => sql(`delete from ai_conversations where title like '${TAG}%'`);

test.beforeAll(() => {
  cleanUp();
  repl(`(doseq [c ["One" "Two"]]
    (let [id (:id (wine-cellar.db.api/create-conversation!
                   {:user_email "test@example.com" :title (str "${TAG} " c) :provider "anthropic"}))]
      (dotimes [m 20]
        (wine-cellar.db.api/append-conversation-message!
          {:conversation_id id :is_user (even? m)
           :content (str (if (#{5 12} m) "zzneedle " "")
                         c " message " m " " (apply str (repeat 30 "lamb and claret ")))}))))`);
});
test.afterAll(cleanUp);

test.use({ viewport: { width: 412, height: 915 }, hasTouch: true, isMobile: true });
test.beforeEach(async ({ context, page }) => {
  await context.addCookies([{
    name: 'auth-token', value: getAuthToken(), domain: 'localhost', path: '/',
  }]);
  await page.goto('/?chat=1');
});

const message = (page, text) => page.getByText(new RegExp(`${text} `));
const arrow = page => page.getByRole('button', { name: 'Scroll to bottom' });
const toggle = page => page.getByTitle(/^(Show|Hide) conversations$/);
// How far the message list is from its end
const fromEnd = page => message(page, 'message 19').evaluate(el => {
  while (getComputedStyle(el).overflowY !== 'auto') el = el.parentElement;
  return Math.round(el.scrollHeight - el.scrollTop - el.clientHeight);
});

test('a conversation opens at its end, and the arrow leads back there', async ({ page }) => {
  await toggle(page).click();
  for (const name of ['One', 'Two']) {
    await page.getByText(`${TAG} ${name}`).click();
    await expect(message(page, `${name} message 19`)).toBeAttached();
    await expect.poll(() => fromEnd(page)).toBeLessThan(2);
    await expect(arrow(page)).toHaveCount(0);
  }

  await message(page, 'Two message 3').evaluate(el => el.scrollIntoView());
  await expect(arrow(page)).toBeVisible();
  await arrow(page).click();
  await expect.poll(() => fromEnd(page)).toBeLessThan(2);
  await expect(arrow(page)).toHaveCount(0);

  // Closing the list of conversations goes to the end too
  await message(page, 'Two message 3').evaluate(el => el.scrollIntoView());
  await expect(arrow(page)).toBeVisible();
  await toggle(page).click();
  await expect.poll(() => fromEnd(page)).toBeLessThan(2);
});

test('a conversation that was searched for opens at the match', async ({ page }) => {
  await toggle(page).click();
  await page.getByPlaceholder('Search...').fill('zzneedle  '); // the spaces are ignored
  await expect(page.getByText('2 matches').first()).toBeVisible();
  await page.getByText(`${TAG} One`).click();
  const inView = n => expect.poll(() => message(page, `One message ${n}`).evaluate(el => {
    let box = el;
    while (getComputedStyle(box).overflowY !== 'auto') box = box.parentElement;
    const [a, b] = [el.getBoundingClientRect(), box.getBoundingClientRect()];
    return a.top < b.bottom && a.bottom > b.top;
  })).toBe(true);
  await inView(5);
  await page.getByRole('button', { name: 'next match' }).click();
  await inView(12);
});
