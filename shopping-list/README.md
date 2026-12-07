# Shared Shopping List

A native Android app for a shopping list shared by two people and their AI assistants. The list
lives in a free **Supabase** (Postgres) database you own, and changes show up on the other
phone the moment they're made.

<p>
  <img src="docs/2-list.png" width="200" alt="The list, grouped by aisle">
  <img src="docs/3-suggestions.png" width="200" alt="Autocomplete from purchase history">
  <img src="docs/5-edit-sheet.png" width="200" alt="Editing an item in a bottom sheet">
  <img src="docs/6-dark.png" width="200" alt="Dark theme">
</p>

## How it works

```
 Android app (you) ───────┐  signed in (email + password)
 Android app (partner) ───┼──── HTTPS: /rest/v1/rpc/* ──────▶ Supabase project
                          └──── WebSocket: Realtime ◀──────   ├─ items     (the list)
 AI agent (HTTP) ──────────── /rest/v1/rpc/agent_api ───────▶ ├─ catalog   (prefill data)
 AI agent (Supabase connector / SQL) ───────────────────────▶ └─ triggers  (all the list logic)
```

- **Supabase is the database.** You can browse and edit the list in its Table Editor.
- **All the list logic lives in the database** ([`supabase/schema.sql`](supabase/schema.sql)), in
  triggers, so it behaves the same however a change arrives. That includes the app, an agent's
  HTTP call, an agent running SQL, or you typing into the Table Editor.
- **Access:** you and your partner each have a Supabase account (sign-ups are switched off, so
  nobody else can join). Row-level security means anonymous requests can't see anything. Each
  agent gets its own revocable token for the agent API.
- **Live updates:** the app subscribes to Supabase Realtime, so an item your partner or an agent
  adds appears within a second. A slow background poll is only a safety net.
- **Prefill:** every item ever added is learned into the `catalog` table with its category, usual
  quantity and how often you buy it. The app uses that to:
  - suggest items as you type ("mil" → *Milk*, *Mild cheddar*, *Almond milk*);
  - show your **usuals** (most-bought items not already on the list) as one-tap chips;
  - fill in the category and spelling for known items, so "milk" goes under *Dairy & Eggs*;
  - **remember anything new you add**, immediately and even offline. It keeps autocompleting
    after you tick it off or clear it, and renaming an item teaches the new name too. Names are
    tidied as they're learned ("  dragon   fruit" becomes "Dragon fruit").

  The catalog starts with the household's own ~100 regular items
  ([`supabase/seed.sql`](supabase/seed.sql)), each with its usual quantity and a starting count
  based on how often it's bought, so staples like eggs and bread are the usuals from day one.

### App features

- The list is grouped by category or aisle, with quantities lined up on the right. Rows show
  notes, and who added an item only when it wasn't you.
- **Tap** or **swipe right** to tick an item off; it moves into a collapsible *In the basket*
  section (tap or swipe right again to put it back). **Swipe left** to delete it.
  **Long-press** to edit it in a bottom sheet (with − / + for quantities). Deleting and clearing
  the basket can be undone from the snackbar.
- Type `2 milk`, `milk x2` or `500g flour` and the quantity is parsed out. The keyboard stays up
  so you can add several things in a row, and the item you just added scrolls into view and
  briefly lights up (also when it merged into something already on the list).
- It **works offline:** changes are queued on the phone, shown immediately, and sent when the
  signal comes back (useful in the back of a supermarket). Retries are safe because every change
  carries an id and the database ignores repeats.
- Adding something that's already on the list updates the existing item rather than creating a
  duplicate. This matters when two people and an agent all add "milk".
- Being offline is normal in a shop: the header quietly says *Offline* and how many changes are
  waiting, rather than showing an error.
- **Share list** (⋮ menu) sends the list as plain text to any app.
- **Share a recipe into the app:** share text from any app (a recipe, a message) to *Shopping*
  and it offers to add one item per line.
- **One-tap partner setup:** *Settings → Share setup with your partner* sends a
  `shoppinglist://setup?...` link that fills in the project details. They then sign in with
  their own email and password. The link never contains a password.
- Long-press a suggestion to stop it being suggested.
- Material 3 with a collapsing title, dynamic colour on Android 12+, dark theme, haptic feedback
  when ticking, and TalkBack actions for edit and delete.

## Setup (about 15 minutes)

### 1. Create the Supabase project

1. Sign up at [supabase.com](https://supabase.com) (free plan) and create a **new project**. Pick
   the region nearest you and save the database password somewhere safe. The app doesn't need it.
2. Open **SQL Editor → New query**, paste all of [`supabase/schema.sql`](supabase/schema.sql)
   and click **Run**.
3. Open a new query, paste [`supabase/seed.sql`](supabase/seed.sql) and **Run** it. That loads the
   starting catalog.

Both scripts are safe to run again. Re-run `schema.sql` after updating this repo to pick up
changes; it never deletes data.

### 2. Add the two of you, and lock the door

1. Open **Authentication → Sign In / Providers** (called *Providers* or *Settings* in some
   versions) and turn **off** *Allow new users to sign up*. Leave the **Email** provider on.
2. Open **Authentication → Users → Add user → Create new user**. Add yourself, then your partner,
   each with an email and password. Tick *Auto Confirm User* so no confirmation email is needed.

### 3. Find the project URL and publishable key

Open **Project Settings → API Keys** (or *Settings → API*). You need:

- the **Project URL**, like `https://abcdefghijkl.supabase.co`;
- the **publishable key** (`sb_publishable_…`). The older *anon* key works too.

These two identify the project. They're designed to be built into apps, and they don't give
access to the list without a sign-in. **Never** put the *secret* / *service_role* key in the app
or give it to an agent.

### 4. Install the app

Install `SharedShoppingList.apk`, or build it yourself. You need JDK 17+ and the Android SDK, or
just Android Studio:

```bash
cd shopping-list/android
./gradlew assembleRelease     # → app/build/outputs/apk/release/app-release.apk
```

Or open `shopping-list/android` in Android Studio and click **Run** with your phone connected.
Copy the APK to your phone and install it (you'll be asked to allow installs from that source).

The release build is signed with the debug key so it installs straight away, which is fine for
personal sideloading. If you ever publish it, set up a proper signing key first.

### 5. Sign in, and invite your partner

1. Open the app and enter the **Project URL** and **publishable key**. Then sign in with your
   **email** and **password**, and enter the name to show next to the items you add.
2. Go to **⋮ → Settings → Share setup with your partner** and send them the link. When they tap
   it, the app opens with the project details filled in, and they sign in with their own account.
   (If their messaging app doesn't make the link tappable, they can paste the whole link into
   the Project URL field.)

The app keeps a sign-in token, not your password, and renews it automatically.

### 6. Connect your AI agents

See [`AGENTS.md`](AGENTS.md). Short version:

1. Make a token for each agent in the **SQL Editor**:
   ```sql
   insert into private.agent_tokens (name) values ('Claude') returning token;
   ```
   The name is what the list shows as *added by*. To revoke one:
   `delete from private.agent_tokens where name = 'Claude';`
2. Give the agent the project URL, the publishable key and its token, plus `AGENTS.md`. It adds
   things with a single POST:
   ```bash
   curl -s "$URL/rest/v1/rpc/agent_api" -H "apikey: $KEY" -H 'Content-Type: application/json' \
     -d '{"token":"'"$TOKEN"'","action":"add","item":"Limes","quantity":"4"}'
   ```

**Claude's Supabase connector** can also run SQL against the tables directly, and the triggers
tidy those inserts like any other. Note that the connector is authorised for your whole
Supabase account, not just this project. Supabase lets you scope it to a single project, or
keep the list in its own organisation. With an agent token it can only touch the list.

### 7. Keep the free project awake

Free Supabase projects pause after **7 days without activity**. Normal use keeps them awake. To
be safe through a fortnight's holiday, ping the project once a day from an always-on machine
(a media PC, a NAS, a Raspberry Pi):

- **Linux / macOS:** [`scripts/keepalive.sh`](scripts/keepalive.sh). Add it to `crontab -e`:
  ```
  17 9 * * * SUPABASE_URL=https://abcdefghijkl.supabase.co SUPABASE_KEY=sb_publishable_xxx /path/to/keepalive.sh
  ```
- **Windows:** [`scripts/keepalive.ps1`](scripts/keepalive.ps1). It includes the one-line
  command that registers a daily scheduled task.

If the project does pause, open the Supabase dashboard and click **Restore**. Nothing is lost.

## Development

```bash
# Database: runs schema.sql + seed.sql against a local PostgreSQL set up like Supabase
# (roles, publication), then tests triggers, RPCs, RLS and the agent API (Node 18+).
cd shopping-list/supabase/test && npm install
PGHOST=localhost PGUSER=postgres PGPASSWORD=postgres npm test

# Android: unit tests (list logic, offline outbox, Supabase client, token refresh, Realtime)
# and a Robolectric end-to-end/screenshot test that signs in and drives the real UI
# against a fake Supabase.
cd shopping-list/android && ./gradlew testDebugUnitTest
```

To work against a local Supabase (`supabase start`), the app accepts `http://` URLs for
`localhost`, `127.0.0.1` and `10.0.2.2` (the Android emulator's address for your computer).

Layout:

```
supabase/schema.sql   Tables, triggers (tidying, merging, catalog learning), RLS, RPCs, agent API
supabase/seed.sql     Starting catalog (~100 household items)
supabase/test/        Node tests against a real PostgreSQL
scripts/              Keep-alive pings for the free plan
android/app/src/main/java/com/sharedlist/shopping/
  data/        Models, SupabaseBackend (OkHttp + auth/refresh), RealtimeClient (WebSocket),
               SettingsStore (DataStore), ShoppingRepository (outbox + cache)
  domain/      ListLogic: suggestions, quick-entry parsing, optimistic op application, grouping
  ui/          Compose screens + ViewModel
AGENTS.md      Instructions for AI agents
```

## Limits and possible next steps

- If two people edit the *same item* at the same moment, the last write wins.
- There's one list. Several lists (e.g. "Costco") would need a `list` column and a picker.
- The free plan's limits (500 MB database, 2 GB egress a month) are far beyond what a shopping
  list needs.
- The dependencies are pinned to stable late-2024 versions (AGP 8.7, Compose BOM 2024.12,
  targetSdk 35). Android Studio's upgrade assistant can move them forward. Publishing on Google
  Play would need a newer targetSdk.
- Possible additions: a home-screen widget, "running low" voice actions through an assistant,
  and a small MCP server wrapping `agent_api`.
