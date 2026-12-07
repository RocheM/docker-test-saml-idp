# Shared shopping list — guide for AI agents

You can read and change a household shopping list that lives in a Google Sheet. The people
using it see changes on their phones within about 20 seconds.

There are two ways in. Use whichever your tools allow.

## Option A: HTTP API (any agent that can fetch a URL)

Base URL: the Apps Script web app URL, ending in `/exec`. Every call needs `token`.
Every action works as a **GET with query parameters** (handy for fetch-only tools) or as a
**POST with a JSON body**. Responses are JSON with `"ok": true|false`. On failure they also
carry `code` (`unauthorized`, `bad_request`, `not_found` or `server_error`) and `error`.

| Action | Parameters | What it does |
|---|---|---|
| `list` (default) | — | Returns `items` (the list) and `catalog` (everything ever bought, with category, usual quantity and `times_added`). |
| `add` | `item`, optional `quantity`, `category`, `notes`, `by` | Adds an item. If an **unticked item with the same name** is already on the list, that item is updated and the response says `"merged": true`. A known item gets its category automatically. |
| `addMany` | `items`, optional `by` | Adds several items. `items` is a JSON array (`[{"item":"Rice","quantity":"1kg"},"Tea"]`) or a comma/newline-separated string (`2 lemons, flour, milk x3`). |
| `check` | `item` | Ticks an unticked item by name. |
| `setDone` | `id`, `done` (`true`/`false`) | Ticks or unticks an item by id. |
| `update` | `id`, any of `item`, `quantity`, `category`, `notes`, `done` | Edits an item. |
| `delete` | `id` | Removes an item. |
| `clearDone` | — | Removes every ticked item. |
| `suggest` | `q`, optional `limit` | Searches the catalog. |
| `forget` | `item` | Removes an entry from the catalog so it stops being suggested. |

Examples:

```bash
BASE='https://script.google.com/macros/s/XXXX/exec'; TOKEN='...'

# What's on the list?
curl -sL "$BASE?action=list&token=$TOKEN"

# Add one thing (GET)
curl -sL "$BASE?action=add&token=$TOKEN&item=Oat%20milk&quantity=2&by=Claude"

# Add a recipe's worth (POST)
curl -sL "$BASE" -H 'Content-Type: application/json' -d '{
  "token": "'"$TOKEN"'", "action": "addMany", "by": "Claude",
  "items": [{"item":"Chickpeas","quantity":"2 tins"}, {"item":"Coriander"}, "Limes"]
}'
```

`curl` needs `-L`: Apps Script answers with a redirect to `script.googleusercontent.com`.

## Option B: edit the sheet directly (e.g. with a Google Sheets connector)

The spreadsheet has two tabs.

**`List`** has the columns `id | item | quantity | category | notes | added_by | added_at | done | done_at`.

- **To add an item:** append a row. Fill in `item`, plus `quantity`, `category` and `notes` if
  you know them. Put your name in `added_by` (e.g. `Claude`) and `FALSE` in `done`. **Leave
  `id` and `added_at` empty.** The next time anyone's app syncs, the script fills them in,
  takes the category from the catalog, and records the item in the catalog.
- **To tick an item:** set `done` to `TRUE`.
- Don't add a row for something that's already unticked on the list. Update its quantity or
  notes instead.
- Don't rename, delete or reorder the header row.

**`Catalog`** has the columns `item | category | default_quantity | times_added | last_added`.
Read it to find the household's usual spelling and category for an item (e.g. "Oat milk" goes
in "Dairy & Eggs"). Leave it to the script to maintain, apart from deleting a row that
should no longer be suggested.

## Conventions

- **Spelling:** use the catalog's spelling for known items so they merge and group properly
  ("Tinned tomatoes", not "canned tomatoes", if that's what the catalog says).
- **Categories:** reuse an existing category (look at the catalog) instead of making a new one.
  Ours: Fruit & Veg, Dairy & Eggs, Meat & Fish, Chilled & Deli, Bakery, Pantry, Frozen,
  Drinks, Snacks, Household, Toiletries, Baby & Pet.
- **Quantity** is free text: `2`, `500g`, `1 pack`, `2 tins`. Leave it blank if you don't know.
- **Notes** hold the reason or any constraints: `for Friday's curry`, `unscented`, `only if on offer`.
- **Attribution:** always set `by` / `added_by` to your name so the household can see who added what.
- **Ticking and deleting:** only tick, delete or clear items when the person asks you to. Ticking
  normally happens in the shop.
- **Reporting back:** when you add things for a recipe or meal plan, check `list` first and add
  only what's missing. Then say what you added and what was already on the list.

## Snippet for an assistant's custom instructions

> We keep our shopping list in a Google Sheet (the "List" tab). To add something, append a row
> with `item`, optional `quantity`/`category`/`notes`, `added_by` = your name, `done` = FALSE,
> and leave `id` blank. Use the spelling and category from the "Catalog" tab when the item is
> there. Never tick or delete items unless I ask.
> (Or, via HTTP: `GET <URL>?token=<TOKEN>&action=add&item=...&by=<your name>`.)
