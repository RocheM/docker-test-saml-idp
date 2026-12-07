// Tests schema.sql + seed.sql against a local PostgreSQL configured like Supabase
// (anon/authenticated roles, Supabase's default grants, a supabase_realtime publication).
//
//   cd shopping-list/supabase/test && npm install && npm test
//
// Connection: PGHOST/PGPORT/PGUSER/PGPASSWORD (default localhost:5432 postgres/postgres).
// Creates and drops a database called shopping_list_test.
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const { Client } = require('pg');

const DB = 'shopping_list_test';
const conn = {
  host: process.env.PGHOST || 'localhost',
  port: Number(process.env.PGPORT || 5432),
  user: process.env.PGUSER || 'postgres',
  password: process.env.PGPASSWORD || 'postgres',
};
const schemaSql = fs.readFileSync(path.join(__dirname, '..', 'schema.sql'), 'utf8');
const seedSql = fs.readFileSync(path.join(__dirname, '..', 'seed.sql'), 'utf8');

let admin; // superuser, like the Supabase SQL editor
let user;  // a signed-in household member (role authenticated)
let anon;  // a request with just the publishable key (role anon)

async function connectAs(role) {
  const c = new Client({ ...conn, database: DB });
  await c.connect();
  if (role) await c.query(`set role ${role}`);
  return c;
}

/** Calls a function with named arguments, the way PostgREST does for /rest/v1/rpc/<fn>. */
async function rpc(client, fn, args = {}) {
  const names = Object.keys(args);
  const sql = `select public.${fn}(${names.map((n, i) => `"${n}" => $${i + 1}`).join(', ')}) as r`;
  // jsonb parameters arrive as JSON (PostgREST passes the JSON value through), others as text.
  const vals = names.map(n => (n === 'items' || (args[n] !== null && typeof args[n] === 'object') ? JSON.stringify(args[n]) : args[n]));
  return (await client.query(sql, vals)).rows[0].r;
}

const catalogRow = async name =>
  (await admin.query('select * from public.catalog where name_key = public.norm_name($1)', [name])).rows[0];
const items = async () => (await admin.query('select * from public.items order by added_at, item')).rows;

test.before(async () => {
  const root = new Client({ ...conn, database: 'postgres' });
  await root.connect();
  await root.query(`drop database if exists ${DB} with (force)`);
  await root.query(`create database ${DB}`);
  for (const r of ['anon', 'authenticated', 'service_role']) {
    await root.query(`do $$ begin create role ${r} nologin; exception when duplicate_object then null; end $$`);
  }
  await root.end();

  admin = await connectAs(null);
  // What Supabase sets up before you run anything.
  await admin.query(`
    grant usage on schema public to anon, authenticated;
    alter default privileges in schema public grant all on tables to anon, authenticated;
    alter default privileges in schema public grant all on functions to anon, authenticated;
    alter default privileges in schema public grant all on sequences to anon, authenticated;
    create publication supabase_realtime;
  `);
  // Both files must be safe to run twice.
  await admin.query(schemaSql);
  await admin.query(schemaSql);
  await admin.query(seedSql);
  await admin.query(seedSql);
  user = await connectAs('authenticated');
  anon = await connectAs('anon');
});

test.after(async () => {
  for (const c of [user, anon, admin]) await c?.end();
});

test.beforeEach(async () => {
  await admin.query('delete from public.items');
  await admin.query('delete from public.catalog');
  await admin.query(seedSql); // a fresh, freshly seeded catalog for every test
});

test('seed: 103 household items, staples first, never-suggest list absent', async () => {
  const { rows } = await admin.query('select item, times_added from public.catalog order by times_added desc, item');
  assert.equal(rows.length, 103);
  assert.deepEqual(rows.slice(0, 5).map(r => r.item),
    ['Eggs', 'Bananas', "Brennan's Be Good wholemeal", 'FIZZIQUE', 'Low-fat milk']);
  assert.equal((await catalogRow('garam masala')).times_added, 1);
  assert.equal((await catalogRow('lean beef mince')).times_added, 5); // 1.5/month x 3, rounded half up
  assert.equal(await catalogRow('broccoli'), undefined);
});

test('seed merges into a catalog in use without losing learned data', async () => {
  await admin.query(`insert into public.catalog (item, category, times_added) values ('Cereal', 'Pantry', 0), ('Broccoli', 'Fruit & Veg', 3)`);
  await admin.query(`update public.catalog set times_added = 40, default_quantity = '6', category = 'Dairy' where item = 'Eggs'`);
  await admin.query(seedSql);
  assert.equal(await catalogRow('cereal'), undefined);   // never used -> dropped
  assert.equal(await catalogRow('broccoli'), undefined); // never-suggest -> dropped
  const eggs = await catalogRow('eggs');
  assert.deepEqual([eggs.category, eggs.default_quantity, eggs.times_added], ['Dairy & Eggs', '6', 40]);
});

test('add_item prefills spelling/category from the catalog and learns', async () => {
  const res = await rpc(user, 'add_item', { p_item: 'chicken BREAST', p_quantity: '2kg', p_added_by: 'Matt' });
  assert.equal(res.ok, true);
  assert.equal(res.merged, false);
  assert.equal(res.item.item, 'Chicken breast');
  assert.equal(res.item.category, 'Meat & Fish');
  assert.equal(res.item.added_by, 'Matt');
  assert.equal(res.item.done, false);
  assert.equal(res.item.name_key, undefined);
  const c = await catalogRow('chicken breast');
  assert.equal(c.times_added, 10); // seeded 9, +1
  assert.equal(c.default_quantity, '2kg');
});

test('add_item merges into an unticked item with the same name', async () => {
  const a = await rpc(user, 'add_item', { p_item: 'Eggs', p_notes: 'large' });
  const b = await rpc(user, 'add_item', { p_item: ' EGGS ', p_quantity: '12', p_notes: 'free range' });
  assert.equal(b.merged, true);
  assert.equal(b.item.id, a.item.id);
  assert.equal(b.item.quantity, '12');
  assert.equal(b.item.notes, 'large; free range');
  assert.equal((await items()).length, 1);
  assert.equal((await catalogRow('eggs')).times_added, 16); // only the first add counts
});

test('add_item with a client id is idempotent (safe to retry)', async () => {
  const id = '3f1c7a9e-0000-4000-8000-000000000001';
  await rpc(user, 'add_item', { p_id: id, p_item: 'Bread' });
  await rpc(user, 'update_item', { p_id: id, p_done: true });
  const again = await rpc(user, 'add_item', { p_id: id, p_item: 'Bread' });
  assert.equal(again.item.id, id);
  assert.equal(again.item.done, true);
  assert.equal(again.merged, false);
  assert.equal((await items()).length, 1);
});

test('anything added keeps autocompleting after it is ticked off and cleared', async () => {
  const added = (await rpc(user, 'add_item', { p_item: '  dragon   fruit ', p_quantity: '2' })).item;
  assert.equal(added.item, 'Dragon fruit');
  const ticked = (await rpc(user, 'update_item', { p_id: added.id, p_done: true })).item;
  assert.equal(ticked.done, true);
  assert.ok(ticked.done_at);
  assert.equal((await rpc(user, 'clear_done')).deleted, 1);
  assert.equal((await items()).length, 0);
  const state = await rpc(user, 'list_state');
  const entry = state.catalog.find(c => c.item === 'Dragon fruit');
  assert.deepEqual([entry.default_quantity, entry.times_added], ['2', 1]);
  assert.equal((await rpc(user, 'add_item', { p_item: 'DRAGON FRUIT' })).item.item, 'Dragon fruit');
  assert.equal((await catalogRow('dragon fruit')).times_added, 2);
});

test('update_item: renames are learned, unticking clears done_at, re-categorising is remembered', async () => {
  const it = (await rpc(user, 'add_item', { p_item: 'oat drink' })).item;
  const renamed = (await rpc(user, 'update_item', { p_id: it.id, p_item: 'oat milk', p_category: 'Dairy & Eggs' })).item;
  assert.equal(renamed.item, 'Oat milk');
  assert.equal((await catalogRow('oat milk')).category, 'Dairy & Eggs');
  const known = (await rpc(user, 'update_item', { p_id: it.id, p_item: 'low-fat MILK' })).item;
  assert.equal(known.item, 'Low-fat milk');
  assert.equal((await catalogRow('low-fat milk')).times_added, 13);
  await rpc(user, 'update_item', { p_id: it.id, p_category: 'Fridge' });
  assert.equal((await catalogRow('low-fat milk')).category, 'Fridge');
  await rpc(user, 'update_item', { p_id: it.id, p_done: true });
  const undone = (await rpc(user, 'update_item', { p_id: it.id, p_done: false })).item;
  assert.equal(undone.done_at, null);
  assert.equal((await rpc(user, 'update_item', { p_id: '3f1c7a9e-0000-4000-8000-00000000dead', p_done: true })).code, 'not_found');
  assert.equal((await rpc(user, 'add_item', { p_item: '   ' })).code, 'bad_request');
});

test('rows inserted directly (Table Editor, SQL, Supabase connector) get the same treatment', async () => {
  await user.query(`insert into public.items (item, quantity, notes, added_by) values ('  oat   milk ', '2', null, 'Claude')`);
  await user.query(`insert into public.items (item) values ('turkey bacon')`);
  await user.query(`insert into public.items (item, quantity) values ('Turkey Bacon', '2 packs')`); // merges
  const rows = await items();
  assert.deepEqual(rows.map(r => [r.item, r.quantity, r.category, r.notes]), [
    ['Oat milk', '2', '', ''],
    ['Turkey bacon', '2 packs', 'Meat & Fish', ''],
  ]);
  assert.equal((await catalogRow('oat milk')).times_added, 1);
  assert.equal((await catalogRow('turkey bacon')).times_added, 3); // seeded 2, +1 (merge doesn't count)
});

test('forget_item and list_state', async () => {
  await rpc(user, 'add_item', { p_item: 'Skyr' });
  assert.equal((await rpc(user, 'forget_item', { p_item: 'low-FAT milk' })).removed, true);
  const state = await rpc(user, 'list_state');
  assert.equal(state.ok, true);
  assert.deepEqual(Object.keys(state.items[0]).sort(),
    ['added_at', 'added_by', 'category', 'done', 'done_at', 'id', 'item', 'notes', 'quantity']);
  assert.deepEqual(Object.keys(state.catalog[0]).sort(),
    ['category', 'default_quantity', 'item', 'last_added', 'times_added']);
  assert.ok(!state.catalog.some(c => c.item === 'Low-fat milk'));
  assert.equal(state.catalog[0].item, 'Eggs');
});

test('anonymous requests can not read or change the list', async () => {
  await rpc(user, 'add_item', { p_item: 'Skyr' });
  assert.equal((await anon.query('select * from public.items')).rows.length, 0); // RLS hides rows
  assert.equal((await anon.query('select * from public.catalog')).rows.length, 0);
  await assert.rejects(anon.query(`insert into public.items (item) values ('x')`), /row-level security/);
  for (const fn of ['list_state', 'clear_done']) {
    await assert.rejects(rpc(anon, fn), /permission denied/);
  }
  await assert.rejects(rpc(anon, 'add_item', { p_item: 'x' }), /permission denied/);
  await assert.rejects(anon.query('select * from private.agent_tokens'), /permission denied/);
  await assert.rejects(anon.query('select private.learn($1, $2, $3)', ['x', '', '']), /permission denied/);
  assert.equal((await items()).length, 1);
});

test('ping keeps the project alive with just the publishable key', async () => {
  const before = (await admin.query('select pinged_at from private.keepalive')).rows[0].pinged_at;
  const r = await anon.query('select public.ping() as t');
  assert.ok(r.rows[0].t >= before);
});

test('realtime publication includes both tables', async () => {
  const { rows } = await admin.query(`select tablename from pg_publication_tables where pubname = 'supabase_realtime' order by 1`);
  assert.deepEqual(rows.map(r => r.tablename), ['catalog', 'items']);
});

test('agent_api', async () => {
  assert.equal((await rpc(anon, 'agent_api', { token: 'nope', action: 'list' })).code, 'unauthorized');
  const token = (await admin.query(`insert into private.agent_tokens (name) values ('Claude') returning token`)).rows[0].token;
  assert.match(token, /^[0-9a-f]{64}$/);
  const call = args => rpc(anon, 'agent_api', { token, ...args });

  const added = await call({ action: 'add', item: 'oat milk', quantity: '2', notes: 'barista' });
  assert.equal(added.ok, true);
  assert.equal(added.item.added_by, 'Claude');
  assert.equal(added.item.item, 'Oat milk');
  assert.equal((await call({ action: 'add', item: 'skyr', added_by: 'Gemini' })).item.added_by, 'Gemini');

  const many = await call({ action: 'addMany', items: '2 limes, garlic\neggs x6; 3 tins chopped tomatoes' });
  assert.deepEqual(many.results.map(r => [r.item.item, r.item.quantity, r.item.added_by]), [
    ['Limes', '2', 'Claude'], ['Garlic', '', 'Claude'], ['Eggs', '6', 'Claude'], ['Chopped tomatoes', '3 tins', 'Claude'],
  ]);
  const manyJson = await call({ action: 'addMany', items: [{ item: 'Basmati rice', quantity: '1kg' }, '500g flour', 'tea'] });
  assert.deepEqual(manyJson.results.map(r => [r.item.item, r.item.quantity, r.item.category]), [
    ['Basmati rice', '1kg', 'Pantry'], ['Flour', '500g', ''], ['Tea', '', ''],
  ]);

  assert.equal((await call({ action: 'check', item: 'LIMES' })).item.done, true);
  assert.equal((await call({ action: 'check', item: 'limes' })).code, 'not_found');
  const garlic = (await items()).find(r => r.item === 'Garlic');
  assert.equal((await call({ action: 'setDone', id: garlic.id })).item.done, true);
  assert.equal((await call({ action: 'setDone', id: garlic.id, done: false })).item.done, false);
  assert.equal((await call({ action: 'update', id: garlic.id, quantity: '2 bulbs' })).item.quantity, '2 bulbs');

  const sug = await call({ action: 'suggest', q: 'milk' });
  assert.deepEqual(sug.suggestions.map(s => s.item).slice(0, 3), ['Low-fat milk', 'High-protein milk', 'Oat milk']);

  const list = await call({ action: 'list' });
  assert.equal(list.items.length, 9);
  assert.equal((await call({ action: 'clearDone' })).deleted, 1);
  assert.equal((await call({ action: 'delete', id: garlic.id })).deleted, 1);
  assert.equal((await call({ action: 'forget', item: 'tea' })).removed, true);
  assert.equal((await call({ action: 'explode' })).code, 'bad_request');
  assert.equal((await call({ action: 'addMany' })).code, 'bad_request');

  await admin.query(`delete from private.agent_tokens where name = 'Claude'`);
  assert.equal((await call({ action: 'list' })).code, 'unauthorized');
});
