/**
 * Shared Shopping List — Google Apps Script backend.
 *
 * Bind this script to a Google Sheet (Extensions → Apps Script), run `setup()` once,
 * then deploy as a Web app (Execute as: Me, Who has access: Anyone).
 *
 * The sheet has two tabs:
 *   List    — the current shopping list (one row per item)
 *   Catalog — every item ever added, with its usual category/quantity and how often it
 *             was added. This powers autocomplete / prefill in the app.
 *
 * Every request needs `token` (stored in Script Properties as API_TOKEN by setup()).
 * All actions work over GET (query string) or POST (JSON body), so agents that can
 * only fetch URLs can still add items.
 */

var LIST_SHEET = 'List';
var CATALOG_SHEET = 'Catalog';
var LIST_HEADERS = ['id', 'item', 'quantity', 'category', 'notes', 'added_by', 'added_at', 'done', 'done_at'];
var CATALOG_HEADERS = ['item', 'category', 'default_quantity', 'times_added', 'last_added'];

// Household catalog used to seed the Catalog tab: [item, category, usual quantity, times bought per month].
// times_added starts at per_month x SEED_MONTHS (min 1), i.e. roughly SEED_MONTHS of history, so the
// household's staples are the "usuals" from day one; real use then reshapes the ranking.
var SEED_CATALOG = [
  // Fruit & Veg
  ['Bananas', 'Fruit & Veg', '6', 4],
  ['Apples', 'Fruit & Veg', '', 1],
  ['Kiwis', 'Fruit & Veg', '6', 1],
  ['Strawberries', 'Fruit & Veg', '1 punnet', 0.5],
  ['Onions', 'Fruit & Veg', '3', 3],
  ['Red onions', 'Fruit & Veg', '2', 0.5],
  ['Red peppers', 'Fruit & Veg', '3', 3],
  ['Celery', 'Fruit & Veg', '1 head', 1],
  ['Garlic', 'Fruit & Veg', '1 bulb', 2],
  ['Jalapeños', 'Fruit & Veg', '2', 0.5],
  ['Red chillies', 'Fruit & Veg', '', 0.5],
  ['Limes', 'Fruit & Veg', '2', 0.5],
  ['Ginger', 'Fruit & Veg', '', 0.3],
  ['Mushrooms', 'Fruit & Veg', '250g', 1],
  ['Spinach', 'Fruit & Veg', '1 bag', 0.5],
  ['Carrots', 'Fruit & Veg', '', 1],
  ['Potatoes', 'Fruit & Veg', '', 1],
  ['Baby potatoes', 'Fruit & Veg', '1 bag', 0.5],
  ['Green beans', 'Fruit & Veg', '', 0.5],
  ['Cucumber', 'Fruit & Veg', '1', 1],
  ['Salad leaves', 'Fruit & Veg', '1 bag', 0.5],
  // Dairy & Eggs
  ['Eggs', 'Dairy & Eggs', '12', 5],
  ['Low-fat milk', 'Dairy & Eggs', '2L', 4],
  ['High-protein milk', 'Dairy & Eggs', '1L', 3],
  ['0% Greek yogurt', 'Dairy & Eggs', '1 large tub', 3],
  ['Low-fat cottage cheese', 'Dairy & Eggs', '1 tub', 2],
  ['Dunnes protein yogurt pouches', 'Dairy & Eggs', '4', 3],
  ['Skyr', 'Dairy & Eggs', '', 2],
  ['Butter', 'Dairy & Eggs', '', 0.5],
  ['Parmesan', 'Dairy & Eggs', '', 0.3],
  // Meat & Fish
  ['Chicken breast', 'Meat & Fish', '1kg', 3],
  ['Lean beef mince', 'Meat & Fish', '750g', 1.5],
  ["Mallon's turkey sausages", 'Meat & Fish', '1 pack', 2],
  ['Turkey bacon', 'Meat & Fish', '1 pack', 0.5],
  ['Cooking chorizo', 'Meat & Fish', '1 pack', 0.7],
  ['Smoked salmon', 'Meat & Fish', '1 pack', 0.5],
  ['Salmon fillets', 'Meat & Fish', '2', 0.7],
  ['Stewing beef', 'Meat & Fish', '', 0.3],
  // Chilled & Deli
  ['Salmon sushi', 'Chilled & Deli', '', 2.5],
  ['Chicken tikka pieces', 'Chilled & Deli', '1 pack', 0.7],
  ['Hummus', 'Chilled & Deli', '1 tub', 0.7],
  ['Fresh soup', 'Chilled & Deli', '', 0.5],
  ['Garlic baguette', 'Chilled & Deli', '1', 0.5],
  // Bakery
  ["Brennan's Be Good wholemeal", 'Bakery', '1 loaf', 4],
  ['Sourdough loaf', 'Bakery', '1', 1],
  ['Flour tortillas', 'Bakery', '', 0.5],
  // Pantry
  ["Kellogg's Bran Flakes", 'Pantry', '1 box', 3],
  ['Heinz Beanz No Added Sugar', 'Pantry', '4 tins', 3],
  ['Chopped tomatoes', 'Pantry', '4 tins', 2],
  ['Basmati rice', 'Pantry', '1kg', 1],
  ['Jasmine rice', 'Pantry', '1kg', 0.3],
  ['Long-grain rice', 'Pantry', '1kg', 0.3],
  ['Spaghetti', 'Pantry', '500g', 0.5],
  ['Pasta shells', 'Pantry', '500g', 0.3],
  ['Kidney beans', 'Pantry', '2 tins', 0.7],
  ['Black beans', 'Pantry', '1 tin', 0.5],
  ['Chickpeas', 'Pantry', '1 tin', 0.5],
  ['Red lentils', 'Pantry', '500g', 0.2],
  ['Tinned tuna', 'Pantry', '', 0.7],
  ["Patak's curry sauce", 'Pantry', '1 jar', 0.3],
  ['Chicken stock pots', 'Pantry', '', 1],
  ['Beef stock pots', 'Pantry', '', 0.5],
  ['Tomato purée', 'Pantry', '1 tube', 0.3],
  ['Olive oil', 'Pantry', '', 0.5],
  ['Cornflour', 'Pantry', '', 0.1],
  ['Cajun seasoning', 'Pantry', '', 0.2],
  ['Smoked paprika', 'Pantry', '', 0.2],
  ['Ground cumin', 'Pantry', '', 0.2],
  ['Ground coriander', 'Pantry', '', 0.1],
  ['Garlic powder', 'Pantry', '', 0.1],
  ['Dried oregano', 'Pantry', '', 0.1],
  ['Chilli powder', 'Pantry', '', 0.1],
  ['Garam masala', 'Pantry', '', 0.1],
  ['Peanut butter', 'Pantry', '1 jar', 1],
  ['Chia seeds', 'Pantry', '', 0.3],
  ['Granola', 'Pantry', '', 0.5],
  ['Scarlet hot sauce', 'Pantry', '', 0.2],
  ['Sriracha', 'Pantry', '', 0.2],
  ['Tabasco', 'Pantry', '', 0.1],
  ['Old El Paso salsa', 'Pantry', '1 jar', 0.3],
  ['Light mayonnaise', 'Pantry', '', 0.2],
  ['Bulk unflavoured whey', 'Pantry', '', 0.5],
  ['Bulk creatine', 'Pantry', '', 0.2],
  // Frozen
  ['Frozen mixed berries', 'Frozen', '1 bag', 1],
  ['Frozen mango', 'Frozen', '1 bag', 0.5],
  ['Frozen peas', 'Frozen', '1 bag', 0.5],
  // Drinks
  ['FIZZIQUE', 'Drinks', '6', 4],
  ['Coke Zero', 'Drinks', '', 1],
  ['VitHit', 'Drinks', '', 1],
  ['Ground coffee', 'Drinks', '', 1],
  ['Peppermint tea', 'Drinks', '1 box', 0.3],
  ['Alcohol-free beer', 'Drinks', '', 1],
  ['Red wine', 'Drinks', '1 bottle', 2],
  ['Guinness', 'Drinks', '4 pack', 0.5],
  ['Irish whiskey', 'Drinks', '1 bottle', 0.3],
  // Snacks
  ['Lentil chips', 'Snacks', '', 0.5],
  ['Crackers', 'Snacks', '', 0.5],
  // Household
  ['Bin liners', 'Household', '1 roll', 1],
  ['Kitchen roll', 'Household', '', 1],
  ['Coffee filters', 'Household', '1 pack', 0.3],
  ['Freezer bags', 'Household', '1 box', 0.3],
  // Baby & Pet
  ['Cat food pouches', 'Baby & Pet', '', 2],
  ['Cat litter', 'Baby & Pet', '', 1]
];
var SEED_MONTHS = 3;

// Common groceries never to suggest, even if an older generic seed put them in the catalog.
var NEVER_SUGGEST = ['Broccoli'];

// ---------------------------------------------------------------------------
// One-time setup (run from the Apps Script editor)
// ---------------------------------------------------------------------------

/** Creates/repairs the tabs, seeds the catalog and generates an API token. Safe to re-run. */
function setup() {
  var ss = SpreadsheetApp.getActiveSpreadsheet();
  var list = ensureSheet_(ss, LIST_SHEET, LIST_HEADERS);
  var catalog = ensureSheet_(ss, CATALOG_SHEET, CATALOG_HEADERS);

  // Keep quantities as text so "1/2" or "2" are not turned into dates/numbers.
  list.getRange(1, LIST_HEADERS.indexOf('quantity') + 1, list.getMaxRows(), 1).setNumberFormat('@');
  catalog.getRange(1, CATALOG_HEADERS.indexOf('default_quantity') + 1, catalog.getMaxRows(), 1).setNumberFormat('@');

  if (catalog.getLastRow() <= 1) applySeed_(catalog);

  var props = PropertiesService.getScriptProperties();
  var token = props.getProperty('API_TOKEN');
  if (!token) {
    token = Utilities.getUuid().replace(/-/g, '');
    props.setProperty('API_TOKEN', token);
  }
  Logger.log('Setup complete. API token: ' + token);
  return token;
}

/**
 * Merges SEED_CATALOG into an existing Catalog tab: run this from the editor if you ran setup()
 * before the seed list was personalised. It never loses what the app has learned:
 *  - seed items get the seed's spelling and category, a usual quantity if none was learned, and
 *    times_added = max(learned, seeded);
 *  - catalog entries nobody has ever added (times_added 0, e.g. the old generic seed) and
 *    NEVER_SUGGEST items are removed;
 *  - everything else the household has added is kept as is.
 */
function importSeed() {
  var sheet = ensureSheet_(SpreadsheetApp.getActiveSpreadsheet(), CATALOG_SHEET, CATALOG_HEADERS);
  var result = applySeed_(sheet);
  Logger.log('Seed imported: ' + JSON.stringify(result));
  return result;
}

function seedCount_(perMonth) {
  return Math.max(1, Math.round((Number(perMonth) || 0) * SEED_MONTHS));
}

function applySeed_(sheet) {
  var values = sheet.getDataRange().getValues();
  var header = values[0].map(function (h) { return String(h).trim().toLowerCase(); });
  var c = {};
  header.forEach(function (h, i) { if (h && c[h] === undefined) c[h] = i; });

  var seedByKey = {};
  SEED_CATALOG.forEach(function (s) { seedByKey[norm_(s[0])] = s; });
  var never = {};
  NEVER_SUGGEST.forEach(function (n) { never[norm_(n)] = true; });

  var kept = [], seen = {}, result = { added: 0, updated: 0, removed: 0, kept: 0 };
  for (var r = 1; r < values.length; r++) {
    var v = values[r];
    var key = norm_(v[c.item]);
    if (!key) continue;
    var times = Number(v[c.times_added]) || 0;
    var seed = seedByKey[key];
    if (never[key] || (!seed && times === 0)) { result.removed++; continue; }
    if (seed && !seen[key]) {
      v[c.item] = seed[0];
      v[c.category] = seed[1] || v[c.category];
      if (!str_(v[c.default_quantity])) v[c.default_quantity] = seed[2];
      v[c.times_added] = Math.max(times, seedCount_(seed[3]));
      result.updated++;
    } else if (seed) {
      result.removed++; // duplicate row for the same item
      continue;
    } else {
      result.kept++;
    }
    seen[key] = true;
    kept.push(v);
  }
  SEED_CATALOG.forEach(function (s) {
    var key = norm_(s[0]);
    if (seen[key] || never[key]) return;
    var v = header.map(function () { return ''; });
    v[c.item] = s[0];
    v[c.category] = s[1];
    v[c.default_quantity] = s[2];
    v[c.times_added] = seedCount_(s[3]);
    kept.push(v);
    seen[key] = true;
    result.added++;
  });

  if (values.length > 1) sheet.getRange(2, 1, values.length - 1, header.length).clearContent();
  sheet.getRange(1, c.default_quantity + 1, Math.max(sheet.getMaxRows(), kept.length + 1), 1).setNumberFormat('@');
  if (kept.length) sheet.getRange(2, 1, kept.length, header.length).setValues(kept);
  return result;
}

/** Generates a new API token (old one stops working). Run from the editor if the token leaks. */
function rotateToken() {
  var token = Utilities.getUuid().replace(/-/g, '');
  PropertiesService.getScriptProperties().setProperty('API_TOKEN', token);
  Logger.log('New API token: ' + token);
  return token;
}

// ---------------------------------------------------------------------------
// HTTP entry points
// ---------------------------------------------------------------------------

function doGet(e) {
  return respond_(handle_(Object.assign({}, (e && e.parameter) || {})));
}

function doPost(e) {
  var body = {};
  var raw = e && e.postData && e.postData.contents;
  if (raw) {
    try {
      body = JSON.parse(raw);
    } catch (err) {
      return respond_(fail_('bad_request', 'Request body is not valid JSON'));
    }
  }
  return respond_(handle_(Object.assign({}, (e && e.parameter) || {}, body)));
}

function respond_(obj) {
  return ContentService.createTextOutput(JSON.stringify(obj)).setMimeType(ContentService.MimeType.JSON);
}

function fail_(code, message) {
  return { ok: false, code: code, error: message };
}

function handle_(p) {
  var expected = PropertiesService.getScriptProperties().getProperty('API_TOKEN');
  if (!expected) return fail_('server_error', 'Not set up: run setup() in the Apps Script editor');
  if (!p.token || String(p.token) !== expected) return fail_('unauthorized', 'Missing or wrong token');

  var action = String(p.action || 'list');
  var handler = ACTIONS_[action];
  if (!handler) return fail_('bad_request', 'Unknown action: ' + action + '. Valid: ' + Object.keys(ACTIONS_).join(', '));

  var lock = LockService.getScriptLock();
  lock.waitLock(20000);
  try {
    var ctx = new Ctx_(SpreadsheetApp.getActiveSpreadsheet());
    ctx.normalize();
    var result = handler(ctx, p);
    SpreadsheetApp.flush();
    return result;
  } catch (err) {
    if (err && err.isBadRequest) return fail_(err.code || 'bad_request', err.message);
    return fail_('server_error', String(err && err.message || err));
  } finally {
    lock.releaseLock();
  }
}

function badRequest_(message, code) {
  var err = new Error(message);
  err.isBadRequest = true;
  err.code = code || 'bad_request';
  return err;
}

// ---------------------------------------------------------------------------
// Actions
// ---------------------------------------------------------------------------

var ACTIONS_ = {
  /** Returns the list and the catalog (for autocomplete). */
  list: function (ctx) {
    return { ok: true, items: ctx.items(), catalog: ctx.catalog(), server_time: new Date().toISOString() };
  },

  /** Lightweight catalog search: ?action=suggest&q=mil */
  suggest: function (ctx, p) {
    var q = String(p.q || '').trim().toLowerCase();
    var limit = Number(p.limit) || 10;
    var matches = ctx.catalog().filter(function (c) { return !q || c.item.toLowerCase().indexOf(q) !== -1; });
    matches.sort(function (a, b) { return b.times_added - a.times_added || a.item.localeCompare(b.item); });
    return { ok: true, suggestions: matches.slice(0, limit) };
  },

  /** Adds one item. If an unticked item with the same name is already on the list it is updated instead. */
  add: function (ctx, p) {
    var r = ctx.add(p);
    return { ok: true, item: r.item, merged: r.merged };
  },

  /**
   * Adds several items. `items` may be a JSON array of objects/strings, or (over GET)
   * a comma/newline separated string: ?action=addMany&items=milk,2 eggs,bread
   */
  addMany: function (ctx, p) {
    var list = p.items;
    if (typeof list === 'string') {
      var s = list.trim();
      if (s.charAt(0) === '[') {
        try { list = JSON.parse(s); } catch (e) { throw badRequest_('items is not valid JSON'); }
      } else {
        list = s.split(/[\n,;]+/);
      }
    }
    if (!Array.isArray(list) || !list.length) throw badRequest_('items must be a non-empty list');
    var results = list
      .map(function (x) { return typeof x === 'string' ? parseQuick_(x) : x; })
      .filter(function (x) { return x && String(x.item || '').trim(); })
      .map(function (x) {
        if (!x.by && p.by) x.by = p.by;
        var r = ctx.add(x);
        return { item: r.item, merged: r.merged };
      });
    return { ok: true, results: results };
  },

  /** Updates fields of an item by id: item, quantity, category, notes, done. */
  update: function (ctx, p) {
    return { ok: true, item: ctx.update(p) };
  },

  /** Ticks/unticks an item: ?action=setDone&id=...&done=true */
  setDone: function (ctx, p) {
    return { ok: true, item: ctx.update({ id: p.id, done: p.done === undefined ? true : p.done }) };
  },

  /** Ticks an item by name (handy for agents): ?action=check&item=milk */
  check: function (ctx, p) {
    var row = ctx.findOpenByName(String(p.item || ''));
    if (!row) throw badRequest_('No unticked item named "' + p.item + '"', 'not_found');
    return { ok: true, item: ctx.update({ id: row.id, done: true }) };
  },

  /** Removes an item from the list by id. Removing a missing id is not an error (idempotent). */
  'delete': function (ctx, p) {
    if (!p.id) throw badRequest_('id is required');
    return { ok: true, deleted: ctx.deleteIds([String(p.id)]) };
  },

  /** Removes every ticked item from the list (they stay in the catalog). */
  clearDone: function (ctx) {
    var ids = ctx.items().filter(function (i) { return i.done; }).map(function (i) { return i.id; });
    return { ok: true, deleted: ctx.deleteIds(ids) };
  },

  /** Removes an entry from the catalog so it stops being suggested. */
  forget: function (ctx, p) {
    return { ok: true, removed: ctx.forget(String(p.item || '')) };
  }
};

// ---------------------------------------------------------------------------
// Sheet access
// ---------------------------------------------------------------------------

function Ctx_(ss) {
  this.list = ensureSheet_(ss, LIST_SHEET, LIST_HEADERS);
  this.cat = ensureSheet_(ss, CATALOG_SHEET, CATALOG_HEADERS);
  this.now = new Date();
}

/** Reads a sheet into {cols: name->index, rows: [{rowNum, values}]}. Columns are found by header name. */
Ctx_.prototype.read_ = function (sheet) {
  var values = sheet.getDataRange().getValues();
  var header = (values[0] || []).map(function (h) { return String(h).trim().toLowerCase(); });
  var cols = {};
  header.forEach(function (h, i) { if (h && cols[h] === undefined) cols[h] = i; });
  var rows = [];
  for (var r = 1; r < values.length; r++) rows.push({ rowNum: r + 1, values: values[r] });
  return { cols: cols, rows: rows, width: header.length };
};

Ctx_.prototype.listData_ = function () {
  if (!this.listCache_) this.listCache_ = this.read_(this.list);
  return this.listCache_;
};

Ctx_.prototype.catData_ = function () {
  if (!this.catCache_) this.catCache_ = this.read_(this.cat);
  return this.catCache_;
};

Ctx_.prototype.invalidate_ = function () {
  this.listCache_ = null;
  this.catCache_ = null;
};

Ctx_.prototype.toItem_ = function (d, row) {
  var v = row.values, c = d.cols;
  return {
    id: str_(v[c.id]),
    item: str_(v[c.item]),
    quantity: str_(v[c.quantity]),
    category: str_(v[c.category]),
    notes: str_(v[c.notes]),
    added_by: str_(v[c.added_by]),
    added_at: iso_(v[c.added_at]),
    done: bool_(v[c.done]),
    done_at: iso_(v[c.done_at]),
    _row: row.rowNum
  };
};

Ctx_.prototype.items = function () {
  var d = this.listData_(), self = this;
  return d.rows
    .map(function (r) { return self.toItem_(d, r); })
    .filter(function (i) { return i.id && i.item; })
    .map(stripRow_);
};

Ctx_.prototype.catalog = function () {
  var d = this.catData_(), c = d.cols;
  return d.rows
    .map(function (r) {
      var v = r.values;
      return {
        item: str_(v[c.item]),
        category: str_(v[c.category]),
        default_quantity: str_(v[c.default_quantity]),
        times_added: Number(v[c.times_added]) || 0,
        last_added: iso_(v[c.last_added])
      };
    })
    .filter(function (e) { return e.item; });
};

/**
 * Rows typed straight into the sheet (by a person or an agent using a Sheets integration)
 * usually have no id. Give them one, fill in defaults, learn them into the catalog.
 */
Ctx_.prototype.normalize = function () {
  var d = this.listData_(), c = d.cols, self = this, changed = false;
  d.rows.forEach(function (row) {
    var v = row.values;
    var name = str_(v[c.item]);
    if (!name || str_(v[c.id])) return;
    v[c.id] = newId_();
    var known = self.findCatalog_(name);
    v[c.item] = name = known ? str_(known.values[self.catData_().cols.item]) : tidyName_(name);
    if (!v[c.added_at]) v[c.added_at] = self.now;
    if (!str_(v[c.added_by])) v[c.added_by] = 'sheet';
    v[c.done] = bool_(v[c.done]);
    if (!str_(v[c.category])) v[c.category] = self.learnedCategory_(name);
    self.list.getRange(row.rowNum, 1, 1, v.length).setValues([v]);
    self.learn_(name, str_(v[c.category]), str_(v[c.quantity]));
    changed = true;
  });
  if (changed) this.invalidate_();
};

Ctx_.prototype.findRowById_ = function (id) {
  var d = this.listData_(), self = this;
  for (var i = 0; i < d.rows.length; i++) {
    if (str_(d.rows[i].values[d.cols.id]) === id) return self.toItem_(d, d.rows[i]);
  }
  return null;
};

Ctx_.prototype.findOpenByName = function (name) {
  var key = norm_(name), d = this.listData_();
  for (var i = 0; i < d.rows.length; i++) {
    var it = this.toItem_(d, d.rows[i]);
    if (it.id && !it.done && norm_(it.item) === key) return it;
  }
  return null;
};

Ctx_.prototype.learnedCategory_ = function (name) {
  var e = this.findCatalog_(name);
  return e ? str_(e.values[this.catData_().cols.category]) : '';
};

Ctx_.prototype.findCatalog_ = function (name) {
  var key = norm_(name), d = this.catData_();
  for (var i = 0; i < d.rows.length; i++) {
    if (norm_(d.rows[i].values[d.cols.item]) === key) return d.rows[i];
  }
  return null;
};

/** Records that `name` was added: bumps its count, remembers category/quantity. */
Ctx_.prototype.learn_ = function (name, category, quantity) {
  var d = this.catData_(), c = d.cols;
  var row = this.findCatalog_(name);
  if (row) {
    var v = row.values;
    v[c.times_added] = (Number(v[c.times_added]) || 0) + 1;
    v[c.last_added] = this.now;
    if (category) v[c.category] = category;
    if (quantity) v[c.default_quantity] = quantity;
    this.cat.getRange(row.rowNum, 1, 1, v.length).setValues([v]);
  } else {
    var nv = blankRow_(d);
    nv[c.item] = name;
    nv[c.category] = category || '';
    nv[c.default_quantity] = quantity || '';
    nv[c.times_added] = 1;
    nv[c.last_added] = this.now;
    this.cat.appendRow(nv);
    this.catCache_ = null;
  }
};

/** Updates only the catalog's category for `name` (when someone re-categorises an item). */
Ctx_.prototype.learnCategory_ = function (name, category) {
  var row = this.findCatalog_(name);
  if (!row || !category) return;
  var c = this.catData_().cols;
  row.values[c.category] = category;
  this.cat.getRange(row.rowNum, 1, 1, row.values.length).setValues([row.values]);
};

Ctx_.prototype.add = function (p) {
  var name = String(p.item || p.name || '').trim();
  if (!name) throw badRequest_('item is required');
  var quantity = p.quantity === undefined || p.quantity === null ? '' : String(p.quantity).trim();
  var notes = p.notes ? String(p.notes).trim() : '';
  var category = p.category ? String(p.category).trim() : '';
  var id = p.id ? String(p.id) : '';

  // Idempotency: the app retries queued requests, so an id we have already seen is a no-op.
  if (id) {
    var existingById = this.findRowById_(id);
    if (existingById) return { item: stripRow_(existingById), merged: false };
  }

  // Don't duplicate something already on the list — update it instead.
  var open = this.findOpenByName(name);
  if (open) {
    var fields = { id: open.id };
    if (quantity) fields.quantity = quantity;
    if (notes) fields.notes = open.notes && open.notes !== notes ? open.notes + '; ' + notes : notes;
    if (category) fields.category = category;
    return { item: this.update(fields), merged: true };
  }

  var learned = this.findCatalog_(name);
  var cc = this.catData_().cols;
  if (!category && learned) category = str_(learned.values[cc.category]);
  // Use the catalog's spelling for known items (e.g. "milk" -> "Milk"); tidy up new ones.
  name = learned ? (str_(learned.values[cc.item]) || name) : tidyName_(name);

  var d = this.listData_(), c = d.cols;
  var v = blankRow_(d);
  v[c.id] = id || newId_();
  v[c.item] = name;
  v[c.quantity] = quantity;
  v[c.category] = category;
  v[c.notes] = notes;
  v[c.added_by] = p.by ? String(p.by) : (p.added_by ? String(p.added_by) : 'api');
  v[c.added_at] = this.now;
  v[c.done] = false;
  v[c.done_at] = '';
  this.list.appendRow(v);
  this.learn_(name, category, quantity);
  this.invalidate_();
  return { item: stripRow_(this.findRowById_(v[c.id])), merged: false };
};

Ctx_.prototype.update = function (p) {
  if (!p.id) throw badRequest_('id is required');
  var it = this.findRowById_(String(p.id));
  if (!it) throw badRequest_('No item with id ' + p.id, 'not_found');
  var d = this.listData_(), c = d.cols;
  var row = d.rows.filter(function (r) { return r.rowNum === it._row; })[0];
  var v = row.values;
  var oldName = str_(v[c.item]);
  ['item', 'quantity', 'category', 'notes'].forEach(function (f) {
    if (p[f] !== undefined && p[f] !== null) v[c[f]] = String(p[f]).trim();
  });
  // A rename (e.g. "milk" -> "oat milk") teaches the catalog the new name so it autocompletes too.
  var renamed = p.item !== undefined && p.item !== null && String(p.item).trim() &&
    norm_(p.item) !== norm_(oldName);
  if (renamed) {
    var known = this.findCatalog_(String(p.item));
    v[c.item] = known ? str_(known.values[this.catData_().cols.item]) : tidyName_(p.item);
    if (!str_(v[c.category]) && known) v[c.category] = str_(known.values[this.catData_().cols.category]);
  }
  if (p.done !== undefined && p.done !== null) {
    var done = bool_(p.done);
    if (done !== bool_(v[c.done])) v[c.done_at] = done ? this.now : '';
    v[c.done] = done;
  }
  this.list.getRange(row.rowNum, 1, 1, v.length).setValues([v]);
  if (renamed) this.learn_(str_(v[c.item]), str_(v[c.category]), str_(v[c.quantity]));
  else if (p.category) this.learnCategory_(str_(v[c.item]), String(p.category).trim());
  this.invalidate_();
  return stripRow_(this.findRowById_(String(p.id)));
};

Ctx_.prototype.deleteIds = function (ids) {
  var want = {};
  ids.forEach(function (id) { want[id] = true; });
  var d = this.listData_(), c = d.cols;
  var rowNums = d.rows
    .filter(function (r) { return want[str_(r.values[c.id])]; })
    .map(function (r) { return r.rowNum; })
    .sort(function (a, b) { return b - a; }); // bottom-up so row numbers stay valid
  var self = this;
  rowNums.forEach(function (n) { self.list.deleteRow(n); });
  this.invalidate_();
  return rowNums.length;
};

Ctx_.prototype.forget = function (name) {
  var row = this.findCatalog_(name);
  if (!row) return false;
  this.cat.deleteRow(row.rowNum);
  this.invalidate_();
  return true;
};

// ---------------------------------------------------------------------------
// Helpers
// ---------------------------------------------------------------------------

function ensureSheet_(ss, name, headers) {
  var sh = ss.getSheetByName(name);
  if (!sh) sh = ss.insertSheet(name);
  var lastCol = Math.max(sh.getLastColumn(), 1);
  var existing = sh.getRange(1, 1, 1, lastCol).getValues()[0].map(function (h) { return String(h).trim().toLowerCase(); });
  if (!existing.some(function (h) { return h; })) {
    sh.getRange(1, 1, 1, headers.length).setValues([headers]);
    sh.setFrozenRows(1);
    return sh;
  }
  // Append any missing required columns (keeps user-added/reordered columns intact).
  var missing = headers.filter(function (h) { return existing.indexOf(h) === -1; });
  if (missing.length) {
    sh.getRange(1, sh.getLastColumn() + 1, 1, missing.length).setValues([missing]);
  }
  return sh;
}

function blankRow_(d) {
  var width = Math.max(d.width, Object.keys(d.cols).length);
  var v = [];
  for (var i = 0; i < width; i++) v.push('');
  return v;
}

function stripRow_(item) {
  if (!item) return item;
  var out = {};
  Object.keys(item).forEach(function (k) { if (k !== '_row') out[k] = item[k]; });
  return out;
}

function newId_() {
  return Utilities.getUuid();
}

function str_(v) {
  if (v === null || v === undefined) return '';
  if (v instanceof Date) return v.toISOString();
  return String(v).trim();
}

function iso_(v) {
  if (!v) return '';
  if (v instanceof Date) return isNaN(v.getTime()) ? '' : v.toISOString();
  return String(v);
}

function bool_(v) {
  if (v === true || v === false) return v;
  var s = String(v === null || v === undefined ? '' : v).trim().toLowerCase();
  return s === 'true' || s === 'yes' || s === 'y' || s === 'x' || s === '1' || s === 'done' || s === '✓';
}

/** "  dragon   fruit" -> "Dragon fruit": trims, collapses spaces, capitalises the first letter. */
function tidyName_(s) {
  var t = String(s || '').trim().replace(/\s+/g, ' ');
  return t.charAt(0).toUpperCase() + t.slice(1);
}

function norm_(s) {
  return String(s || '').trim().toLowerCase().replace(/\s+/g, ' ');
}

/** "2 milk", "milk x2", "500g flour" -> {item, quantity}. */
function parseQuick_(text) {
  var s = String(text || '').trim();
  if (!s) return null;
  var m = s.match(/^(\d+(?:[.,]\d+)?\s*(?:x|kg|g|l|ml|pk|pack|packs|pcs|tins?|cans?|bottles?)?)\s+(.+)$/i);
  if (m) return { item: m[2].trim(), quantity: m[1].replace(/\s*x$/i, '').trim() };
  m = s.match(/^(.+?)\s+x\s*(\d+)$/i);
  if (m) return { item: m[1].trim(), quantity: m[2] };
  return { item: s };
}
