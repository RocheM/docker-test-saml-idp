// Runs Code.gs against an in-memory fake of the Apps Script services.
// Usage: node --test shopping-list/apps-script/test/code.test.js
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const SOURCE = fs.readFileSync(path.join(__dirname, '..', 'Code.gs'), 'utf8');

class FakeRange {
  constructor(sheet, row, col, nRows, nCols) {
    Object.assign(this, { sheet, row, col, nRows, nCols });
  }
  getValues() {
    const out = [];
    for (let r = 0; r < this.nRows; r++) {
      const line = [];
      for (let c = 0; c < this.nCols; c++) {
        const v = (this.sheet.data[this.row - 1 + r] || [])[this.col - 1 + c];
        line.push(v === undefined ? '' : v);
      }
      out.push(line);
    }
    return out;
  }
  setValues(values) {
    values.forEach((line, r) => {
      const idx = this.row - 1 + r;
      while (this.sheet.data.length <= idx) this.sheet.data.push([]);
      line.forEach((v, c) => { this.sheet.data[idx][this.col - 1 + c] = v; });
    });
    return this;
  }
  setNumberFormat() { return this; }
  clearContent() {
    for (let r = 0; r < this.nRows; r++) {
      const line = this.sheet.data[this.row - 1 + r];
      if (line) for (let c = 0; c < this.nCols; c++) line[this.col - 1 + c] = '';
    }
    return this;
  }
}

class FakeSheet {
  constructor(name) { this.name = name; this.data = []; }
  width() { return this.data.reduce((m, r) => Math.max(m, r.length), 0); }
  trim() { while (this.data.length && this.data[this.data.length - 1].every(v => v === '' || v === undefined)) this.data.pop(); }
  getLastRow() { this.trim(); return this.data.length; }
  getLastColumn() { return this.width(); }
  getMaxRows() { return Math.max(this.data.length, 1000); }
  getRange(row, col, nRows = 1, nCols = 1) { return new FakeRange(this, row, col, nRows, nCols); }
  getDataRange() { this.trim(); return new FakeRange(this, 1, 1, Math.max(this.data.length, 1), Math.max(this.width(), 1)); }
  appendRow(v) { this.trim(); this.data.push(v.slice()); }
  deleteRow(n) { this.data.splice(n - 1, 1); }
  setFrozenRows() {}
  // Test helper: rows as objects keyed by header.
  objects() {
    const [h, ...rows] = this.data;
    return rows.map(r => Object.fromEntries(h.map((k, i) => [k, r[i] === undefined ? '' : r[i]])));
  }
}

function load() {
  const sheets = {};
  const props = {};
  let uuid = 0;
  const ss = {
    getSheetByName: n => sheets[n] || null,
    insertSheet: n => (sheets[n] = new FakeSheet(n)),
  };
  const ctx = {
    SpreadsheetApp: { getActiveSpreadsheet: () => ss, flush() {} },
    PropertiesService: {
      getScriptProperties: () => ({ getProperty: k => props[k] || null, setProperty: (k, v) => { props[k] = v; } }),
    },
    LockService: { getScriptLock: () => ({ waitLock() {}, releaseLock() {} }) },
    Utilities: { getUuid: () => `00000000-0000-0000-0000-${String(++uuid).padStart(12, '0')}` },
    ContentService: {
      MimeType: { JSON: 'json' },
      createTextOutput: text => ({ text, setMimeType() { return this; } }),
    },
    Logger: { log() {} },
    console,
  };
  vm.createContext(ctx);
  vm.runInContext(SOURCE, ctx);
  const token = ctx.setup();
  const get = params => JSON.parse(ctx.doGet({ parameter: { token, ...params } }).text);
  const post = body => JSON.parse(ctx.doPost({ parameter: {}, postData: { contents: JSON.stringify({ token, ...body }) } }).text);
  return { ctx, sheets, token, get, post };
}

test('setup creates tabs, seeds catalog and a token', () => {
  const { sheets, token, get } = load();
  assert.ok(token.length >= 16);
  assert.deepEqual(sheets.List.data[0], ['id', 'item', 'quantity', 'category', 'notes', 'added_by', 'added_at', 'done', 'done_at']);
  const res = get({ action: 'list' });
  assert.equal(res.ok, true);
  assert.deepEqual(res.items, []);
  assert.ok(res.catalog.find(c => c.item === 'Low-fat milk' && c.category === 'Dairy & Eggs'));
});

test('rejects bad token and unknown actions', () => {
  const { ctx, get } = load();
  const bad = JSON.parse(ctx.doGet({ parameter: { token: 'nope' } }).text);
  assert.equal(bad.code, 'unauthorized');
  assert.equal(get({ action: 'explode' }).code, 'bad_request');
});

test('add prefills category and spelling from the catalog and bumps its count', () => {
  const { post, get } = load();
  const res = post({ action: 'add', item: 'chicken BREAST', quantity: '2kg', by: 'Matt' });
  assert.equal(res.ok, true);
  assert.equal(res.item.item, 'Chicken breast');
  assert.equal(res.item.category, 'Meat & Fish');
  assert.equal(res.item.added_by, 'Matt');
  assert.equal(res.item.done, false);
  const chicken = get({}).catalog.find(c => c.item === 'Chicken breast');
  assert.equal(chicken.times_added, 10); // seeded 3/month x 3 months, +1
  assert.equal(chicken.default_quantity, '2kg');
});

test('adding something already on the list merges instead of duplicating', () => {
  const { post, get } = load();
  const first = post({ action: 'add', item: 'Eggs' });
  const second = post({ action: 'add', item: ' eggs ', quantity: '12', notes: 'free range' });
  assert.equal(second.merged, true);
  assert.equal(second.item.id, first.item.id);
  const items = get({}).items;
  assert.equal(items.length, 1);
  assert.equal(items[0].quantity, '12');
  assert.equal(items[0].notes, 'free range');
});

test('add with a client id is idempotent (safe to retry)', () => {
  const { post, get } = load();
  post({ action: 'add', id: 'client-1', item: 'Bread' });
  post({ action: 'add', id: 'client-1', item: 'Bread' });
  const items = get({}).items;
  assert.equal(items.length, 1);
  assert.equal(items[0].id, 'client-1');
});

test('new items are learned into the catalog with their category', () => {
  const { post, get } = load();
  post({ action: 'add', item: 'Halloumi', category: 'Dairy & Eggs' });
  post({ action: 'setDone', id: get({}).items[0].id, done: true });
  post({ action: 'clearDone' });
  const again = post({ action: 'add', item: 'halloumi' });
  assert.equal(again.item.item, 'Halloumi');
  assert.equal(again.item.category, 'Dairy & Eggs');
  assert.equal(get({}).catalog.find(c => c.item === 'Halloumi').times_added, 2);
});

test('setDone, update, check, delete and clearDone', () => {
  const { post, get } = load();
  const a = post({ action: 'add', item: 'Apples' }).item;
  const b = post({ action: 'add', item: 'Bananas' }).item;
  const c = post({ action: 'add', item: 'Coffee' }).item;

  const done = post({ action: 'setDone', id: a.id, done: true }).item;
  assert.equal(done.done, true);
  assert.ok(done.done_at);
  const undone = post({ action: 'setDone', id: a.id, done: false }).item;
  assert.equal(undone.done, false);
  assert.equal(undone.done_at, '');

  const upd = post({ action: 'update', id: b.id, quantity: '6', category: 'Fruit' }).item;
  assert.equal(upd.quantity, '6');
  assert.equal(get({}).catalog.find(x => x.item === 'Bananas').category, 'Fruit');

  assert.equal(get({ action: 'check', item: 'coffee' }).item.done, true);
  assert.equal(get({ action: 'check', item: 'coffee' }).code, 'not_found');

  assert.equal(post({ action: 'delete', id: a.id }).deleted, 1);
  assert.equal(post({ action: 'delete', id: a.id }).deleted, 0);
  assert.equal(post({ action: 'clearDone' }).deleted, 1);
  assert.deepEqual(get({}).items.map(i => i.id), [b.id]);
  assert.equal(c.item, 'Coffee');
});

test('update of a missing id is not_found', () => {
  const { post } = load();
  assert.equal(post({ action: 'update', id: 'missing', quantity: '1' }).code, 'not_found');
});

test('addMany over GET parses quantities', () => {
  const { get } = load();
  const res = get({ action: 'addMany', items: '2 limes, garlic, eggs x6', by: 'Claude' });
  assert.equal(res.ok, true);
  const items = get({}).items;
  assert.deepEqual(items.map(i => [i.item, i.quantity, i.added_by]), [
    ['Limes', '2', 'Claude'], ['Garlic', '', 'Claude'], ['Eggs', '6', 'Claude'],
  ]);
});

test('addMany accepts a JSON array of objects', () => {
  const { post } = load();
  const res = post({ action: 'addMany', items: [{ item: 'Rice', quantity: '1kg' }, 'Tea'] });
  assert.equal(res.results.length, 2);
  assert.equal(res.results[0].item.quantity, '1kg');
});

test('rows typed directly into the sheet are normalised and learned', () => {
  const { sheets, get } = load();
  // An agent appends a row with only some columns filled in.
  sheets.List.appendRow(['', 'Oat milk', '2', '', 'barista', 'Claude', '', 'FALSE', '']);
  sheets.List.appendRow(['', 'Turkey bacon', '', '', '', '', '', 'x', '']);
  const res = get({});
  assert.equal(res.items.length, 2);
  const oat = res.items.find(i => i.item === 'Oat milk');
  assert.ok(oat.id);
  assert.ok(oat.added_at);
  assert.equal(oat.done, false);
  assert.equal(oat.added_by, 'Claude');
  const bacon = res.items.find(i => i.item === 'Turkey bacon');
  assert.equal(bacon.done, true);
  assert.equal(bacon.added_by, 'sheet');
  assert.equal(bacon.category, 'Meat & Fish');
  assert.equal(res.catalog.find(c => c.item === 'Oat milk').times_added, 1);
  // Normalisation happens once.
  assert.equal(get({}).catalog.find(c => c.item === 'Oat milk').times_added, 1);
});

test('columns are located by header name, so reordering is safe', () => {
  const { sheets, post, get } = load();
  // Swap the "item" and "notes" columns.
  const h = sheets.List.data[0];
  [h[1], h[4]] = [h[4], h[1]];
  const added = post({ action: 'add', item: 'Pasta', notes: 'penne' }).item;
  assert.equal(added.item, 'Pasta');
  assert.equal(sheets.List.data[1][4], 'Pasta');
  assert.equal(sheets.List.data[1][1], 'penne');
  assert.equal(get({}).items[0].notes, 'penne');
});

test('suggest and forget', () => {
  const { post, get } = load();
  post({ action: 'add', item: 'Mild cheddar' });
  const sug = get({ action: 'suggest', q: 'mil' }).suggestions.map(s => s.item);
  assert.deepEqual(sug, ['Low-fat milk', 'High-protein milk', 'Mild cheddar']); // by popularity
  assert.equal(post({ action: 'forget', item: 'low-fat MILK' }).removed, true);
  assert.ok(!get({}).catalog.some(c => c.item === 'Low-fat milk'));
});

test('invalid JSON body is a bad_request', () => {
  const { ctx } = load();
  const res = JSON.parse(ctx.doPost({ parameter: {}, postData: { contents: '{nope' } }).text);
  assert.equal(res.code, 'bad_request');
});

test('seed: household staples are the most popular, Broccoli is never seeded', () => {
  const { get } = load();
  const cat = get({}).catalog;
  assert.equal(cat.length, 103);
  const top = [...cat].sort((a, b) => b.times_added - a.times_added).slice(0, 5).map(c => c.item);
  assert.deepEqual(top, ['Eggs', 'Bananas', 'Low-fat milk', "Brennan's Be Good wholemeal", 'FIZZIQUE']);
  assert.equal(cat.find(c => c.item === 'Garam masala').times_added, 1); // 0.1/month still >= 1
  assert.equal(cat.find(c => c.item === "Mallon's turkey sausages").default_quantity, '1 pack');
  assert.ok(!cat.some(c => c.item === 'Broccoli'));
});

test('importSeed merges into an existing catalog without losing learned data', () => {
  const { ctx, sheets, post, get } = load();
  const cat = sheets.Catalog;
  // Simulate a catalog from the old generic seed plus some real use.
  cat.data = [cat.data[0],
    ['Broccoli', 'Fruit & Veg', '', 0, ''],          // generic, never used -> removed
    ['Cereal', 'Pantry', '', 0, ''],                 // generic, never used -> removed
    ['Halloumi', 'Dairy & Eggs', '2', 4, ''],        // learned, not in seed -> kept
    ['eggs', 'Dairy', '6', 40, ''],                  // learned and in seed -> category from seed, count kept
  ];
  const result = ctx.importSeed();
  assert.equal(result.removed, 2);
  assert.equal(result.kept, 1);
  assert.equal(result.updated, 1);
  assert.equal(result.added, 102);
  const after = get({}).catalog;
  assert.equal(after.length, 104);
  assert.ok(!after.some(c => c.item === 'Broccoli' || c.item === 'Cereal'));
  assert.equal(after.find(c => c.item === 'Halloumi').times_added, 4);
  const eggs = after.find(c => c.item === 'Eggs');
  assert.deepEqual([eggs.category, eggs.default_quantity, eggs.times_added], ['Dairy & Eggs', '6', 40]);
  // Idempotent.
  ctx.importSeed();
  assert.equal(get({}).catalog.length, 104);
  // And the app keeps working on top of it.
  assert.equal(post({ action: 'add', item: 'skyr' }).item.category, 'Dairy & Eggs');
});

test('anything added keeps autocompleting after it is ticked off and cleared', () => {
  const { post, get } = load();
  const added = post({ action: 'add', item: '  dragon   fruit ', quantity: '2', by: 'Matt' }).item;
  assert.equal(added.item, 'Dragon fruit'); // tidied
  post({ action: 'setDone', id: added.id, done: true });
  let sug = get({ action: 'suggest', q: 'drag' }).suggestions;
  assert.deepEqual(sug.map(s => [s.item, s.default_quantity, s.times_added]), [['Dragon fruit', '2', 1]]);
  post({ action: 'clearDone' });
  assert.deepEqual(get({}).items, []);
  sug = get({ action: 'suggest', q: 'drag' }).suggestions;
  assert.equal(sug[0].item, 'Dragon fruit');
  // Adding it again uses the learned spelling and bumps the count.
  assert.equal(post({ action: 'add', item: 'DRAGON FRUIT' }).item.item, 'Dragon fruit');
  assert.equal(get({}).catalog.find(c => c.item === 'Dragon fruit').times_added, 2);
});

test('renaming an item teaches the catalog the new name', () => {
  const { post, get } = load();
  const it = post({ action: 'add', item: 'milk' }).item;
  const renamed = post({ action: 'update', id: it.id, item: 'oat milk', category: 'Dairy & Eggs' }).item;
  assert.equal(renamed.item, 'Oat milk');
  const oat = get({}).catalog.find(c => c.item === 'Oat milk');
  assert.equal(oat.category, 'Dairy & Eggs');
  assert.equal(oat.times_added, 1);
  // Renaming to a known item adopts its spelling and category.
  const r2 = post({ action: 'update', id: it.id, item: 'low-fat MILK' }).item;
  assert.equal(r2.item, 'Low-fat milk');
  // Changing only the case is not a rename.
  post({ action: 'update', id: it.id, item: 'Low-Fat Milk' });
  assert.equal(get({}).catalog.filter(c => c.item.toLowerCase() === 'low-fat milk').length, 1);
});
