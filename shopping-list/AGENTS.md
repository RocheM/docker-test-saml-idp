# Shared shopping list — guide for AI agents

You can read and change a household shopping list kept in a Supabase (Postgres) database. The
people using it see your changes on their phones within a second or two.

There are two ways in. Use whichever your tools allow.

## Option A: HTTP API (any agent that can make a POST request)

You need three things from the household:

- `URL`: the project URL, like `https://abcdefghijkl.supabase.co`;
- `KEY`: the project's publishable key (`sb_publishable_…`), sent in the `apikey` header;
- `TOKEN`: your own agent token, sent in the JSON body. Your token's name (e.g. "Claude") is
  recorded as *added by*.

Every call is a **POST** to `{URL}/rest/v1/rpc/agent_api` with the headers `apikey: {KEY}` and
`Content-Type: application/json`, and a JSON body holding `token`, `action` and that action's
parameters. GET doesn't work. Responses are JSON with `"ok": true|false`. On failure they
also carry `code` (`unauthorized`, `bad_request` or `not_found`) and `error`.

| `action` | Parameters | What it does |
|---|---|---|
| `list` (default) | — | Returns `items` (the list) and `catalog` (everything ever bought, with category, `default_quantity` and `times_added`). |
| `add` | `item`, optional `quantity`, `category`, `notes`, `added_by` | Adds an item. If an **unticked item with the same name** is already on the list, that item is updated and the response says `"merged": true`. A known item gets its spelling and category from the catalog automatically. |
| `addMany` | `items`, optional `added_by` | Adds several items. `items` is a JSON array (`[{"item":"Rice","quantity":"1kg"},"Tea"]`) or a comma/newline-separated string (`"2 lemons, flour, milk x3"`). |
| `check` | `item` | Ticks an unticked item by name. |
| `setDone` | `id`, `done` (`true`/`false`) | Ticks or unticks an item by id. |
| `update` | `id`, any of `item`, `quantity`, `category`, `notes`, `done` | Edits an item. |
| `delete` | `id` | Removes an item. |
| `clearDone` | — | Removes every ticked item. |
| `suggest` | `q` | Searches the catalog (top 10, most-bought first). |
| `forget` | `item` | Removes an entry from the catalog so it stops being suggested. |

Examples:

```bash
URL='https://abcdefghijkl.supabase.co'; KEY='sb_publishable_...'; TOKEN='...'
api() { curl -s "$URL/rest/v1/rpc/agent_api" -H "apikey: $KEY" -H 'Content-Type: application/json' -d "$1"; }

# What's on the list?
api '{"token":"'"$TOKEN"'","action":"list"}'

# Add one thing
api '{"token":"'"$TOKEN"'","action":"add","item":"Oat milk","quantity":"2"}'

# Add a recipe's worth
api '{"token":"'"$TOKEN"'","action":"addMany","items":[
  {"item":"Chickpeas","quantity":"2 tins","notes":"for Friday'\''s curry"},
  {"item":"Coriander"}, "Limes"]}'
```

## Option B: SQL (e.g. the Claude Supabase connector)

The list is in two tables in the `public` schema. Triggers handle tidying, merging and
learning, so plain SQL is fine.

**`items`** has the columns `id uuid | item | quantity | category | notes | added_by | added_at | done | done_at`.

- **To add an item:** insert a row with only what you know. Always set `added_by`.
  ```sql
  insert into items (item, quantity, notes, added_by) values ('Limes', '4', 'for mojitos', 'Claude');
  ```
  Leave out `id`, `added_at` and `category`. The database fills them in, takes the catalog's
  spelling and category, and **merges into an existing unticked row with the same name** rather
  than duplicating it.
- **To tick an item:** `update items set done = true where id = '…';`
- **To see the list:** `select item, quantity, category, notes, added_by, done from items order by done, category, item;`

**`catalog`** has the columns `item | category | default_quantity | times_added | last_added`.
Read it to find the household's usual spelling and category for an item. The database maintains
it; only delete a row if the household asks for something to stop being suggested.

Don't change the schema, policies or functions, and don't touch the `private` schema.

## Conventions

- **Spelling:** use the catalog's spelling for known items so they merge and group properly
  ("Tinned tomatoes", not "canned tomatoes", if that's what the catalog says). The database also
  matches case-insensitively.
- **Categories:** leave `category` empty for known items; the catalog supplies it. For new
  items reuse an existing category instead of making a new one. Ours: Fruit & Veg,
  Dairy & Eggs, Meat & Fish, Chilled & Deli, Bakery, Pantry, Frozen, Drinks, Snacks,
  Household, Toiletries, Baby & Pet.
- **Quantity** is free text: `2`, `500g`, `1 pack`, `2 tins`. Leave it blank if you don't know.
- **Notes** hold the reason or any constraints: `for Friday's curry`, `unscented`, `only if on offer`.
- **Attribution:** always set `added_by` to your name (the API does it from your token).
- **Ticking and deleting:** only tick, delete or clear items when the person asks you to. Ticking
  normally happens in the shop.
- **Reporting back:** when you add things for a recipe or meal plan, check `list` first and add
  only what's missing. Then say what you added and what was already on the list.

## Snippet for an assistant's custom instructions

> Our shopping list is in Supabase. To add things, POST to
> `<URL>/rest/v1/rpc/agent_api` with header `apikey: <KEY>` and JSON
> `{"token": "<TOKEN>", "action": "add", "item": "...", "quantity": "...", "notes": "..."}`
> (or `"action": "addMany", "items": [...]`; `"action": "list"` to see it). Use the catalog's
> spelling, check the list before adding, and never tick or delete items unless I ask.
