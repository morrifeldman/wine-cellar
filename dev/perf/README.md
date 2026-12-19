# Frontend performance tools

Tools for checking that typing stays smooth on a phone. They drive the
running dev stack (`scripts/start-dev.sh`) with Playwright's Chromium and
need a big enough cellar for slow renders to show:

```bash
dev/perf/seed.sh           # 200 wines, 40 recipes, 40 spirits, 8 long chats
dev/perf/seed.sh clean     # delete them again
```

Everything seeded is named `ZZ ...` (see
`scripts/wine_cellar/scripts/perf_seed.clj`). The wine with tasting notes is
"ZZ Cuvee 0"; its id goes to `dev/perf/.wine-id`.

The regression tests for the same behaviour are in `e2e/text_fields.spec.js`
and run with `npm run test:e2e`. They make their own data and don't need the
seed. Use these tools when changing a text field or how a view reads
app-state, and to measure.

## ime.js: does the app fight the phone keyboard?

A phone keyboard composes a word (the underlined text it offers suggestions
for) and commits it at the space. If the app writes the field's `.value`
while a word is being composed, the keyboard restarts the word. On a phone
that shows as lag, reset suggestions and doubled letters. `ime.js` types
through Chrome's composition API, the way Gboard does, into ten fields
(inline editors, tasting note, WSET, add-wine, recipe, chat, wine search):

```bash
node dev/perf/ime.js                  # all fields, CPU slowed 6x, 110 ms a letter
node dev/perf/ime.js 6 110 chat note  # only fields whose name contains these
```

```
recipe name
  writes to field: 0 (mid-composition 0, changed text 0)  event p50 16ms p90 24ms
  result intact
```

- **mid-composition** writes are the harmful kind; this should be 0
- **event p50/p90**: how long the browser took to handle input events at
  that CPU speed (6x is roughly a mid-range Android phone)
- **result**: whether the field holds exactly what was typed

It exits non-zero if any field gets a mid-composition write or the wrong
text. For comparison, a field on reagent-mui's own text-field (what
`wine-cellar.views.components.text-field` replaces) gets 76 writes and ends up
"tththe qququiquicquick bbrbrobrowbrown ...".

## renders.js: what re-renders on one interaction?

```bash
node dev/perf/renders.js /bar/recipes type "label=Search recipes" -v
node dev/perf/renders.js "/wine/WINE?note=new" type css=textarea
node dev/perf/renders.js / click 'css=[aria-label="Select wine"] >> nth=2' -v
```

`WINE` in the path becomes the seeded wine's id; the target is `label=`,
`ph=` (placeholder) or `css=`; `-v` lists the components that rendered,
by namespaced name:

```
31 renders across 6 components (6 a keystroke)
    6 ReagentInput
    5 components.form.bound_text_field
    ...
```

Typing into a field should render the field's own few components (about 6
a keystroke) and nothing else. A view that shows up on every keystroke
usually reads more of app-state than it uses: see "Reading app-state in
views" in AGENTS.md and section 7 of `docs/code-quality-improvements.md`.

The same counter is in `dev/test_helpers.js` (`startRenderCount`,
`renderCounts`), along with `getIn`/`setIn` for app-state and `repl`/`sql`
for the backend, for use in your own scripts and in e2e tests.
