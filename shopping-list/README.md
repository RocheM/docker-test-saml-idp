# Shared Shopping List

A native Android app for a shopping list shared by two people and their AI assistants. The list
lives in a **Google Sheet** you own.

<p>
  <img src="docs/2-list.png" width="260" alt="The list, grouped by aisle">
  <img src="docs/3-suggestions.png" width="260" alt="Autocomplete from purchase history">
  <img src="docs/1-setup.png" width="260" alt="First-run setup">
</p>

## How it works

```
 Android app (you) ──┐
 Android app (partner)┼──HTTPS + token──▶ Apps Script web app ──▶ Google Sheet
 AI agent (HTTP)  ────┘                   (bound to the sheet)     ├─ List      (the list)
 AI agent (Sheets connector) ─────────────────────────────────────▶└─ Catalog   (prefill data)
```

- **The Google Sheet is the database.** You can open it in a browser and edit it by hand.
- **A small Apps Script** ([`apps-script/Code.gs`](apps-script/Code.gs)) turns the sheet into a JSON
  API. Because the script runs as you, neither the app nor your partner needs a Google sign-in or
  a Google Cloud project. A shared token protects the API.
- **Prefill:** every item ever added is learned into the `Catalog` tab with its category, usual
  quantity and how often you buy it. The app uses that to:
  - suggest items as you type ("mil" → *Milk*, *Mild cheddar*, *Almond milk*);
  - show your **usuals** (most-bought items not already on the list) as one-tap chips;
  - fill in the category and spelling for known items, so "milk" goes under *Dairy & Eggs*.
  - **remember anything new you add**, immediately and even offline. It keeps autocompleting
    after you tick it off or clear it, and renaming an item teaches the new name too. Names are
    tidied as they're learned ("  dragon   fruit" becomes "Dragon fruit").
  The catalog starts with the household's own ~100 regular items (`SEED_CATALOG` in
  `Code.gs`), each with its usual quantity and a starting count based on how often it's
  bought, so staples like eggs and bread are the usuals from day one.
- **AI agents** can add items through the HTTP API or by appending rows directly in the sheet.
  The script tidies those rows up on the next sync. See [`AGENTS.md`](AGENTS.md).

### App features

- The list is grouped by category or aisle, and ticked items move to an *In the basket* section.
- Type `2 milk`, `milk x2` or `500g flour` and the quantity is parsed out.
- It **works offline:** changes are queued on the phone, shown immediately, and sent when the
  signal comes back (useful in the back of a supermarket). Retries are safe because every change
  carries an id and the server ignores repeats.
- Adding something that's already on the list updates the existing item rather than creating a
  duplicate. This matters when two people and an agent all add "milk".
- The list refreshes every 20 seconds while the app is open, and on pull-to-refresh.
- **Share a recipe into the app:** share text from any app (a recipe, a message) to *Shopping*
  and it offers to add one item per line.
- **One-tap partner setup:** *Settings → Share setup with your partner* sends a
  `shoppinglist://setup?...` link that configures their app.
- Long-press a suggestion to stop it being suggested. Long-press or tap ✎ on an item to edit or
  delete it.
- Material 3, with dynamic colour on Android 12+.

## Setup (about 10 minutes)

### 1. Create the sheet and script

1. Create a new, empty Google Sheet (e.g. "Shopping list"). Only the owner needs access.
   You *can* share it with your partner so they can look at it in a browser, but the app
   doesn't need that.
2. In the sheet, go to **Extensions → Apps Script**.
3. Replace the contents of `Code.gs` with [`apps-script/Code.gs`](apps-script/Code.gs) and save.
4. Choose the `setup` function in the toolbar and click **Run**. Approve the permission prompt.
   Because it's your own unverified script, choose *Advanced → Go to … (unsafe)*.
5. Open **Execution log** and copy the **API token** it printed. If you lose it, find it later
   under *Project Settings → Script Properties → `API_TOKEN`*.

> **Already ran `setup()` with an older version of the script?** Paste the new `Code.gs`, then
> run **`importSeed`** once. It merges the personalised items into the existing catalog and
> drops generic entries nobody has used. Everything the app has learned is kept.

### 2. Deploy it as a web app

1. Go to **Deploy → New deployment**. Click the gear icon and choose **Web app**.
2. Set **Execute as: Me** and **Who has access: Anyone**.
3. Click **Deploy** and copy the **Web app URL** (it ends in `/exec`).
4. Check it works: open `<URL>?token=<TOKEN>` in a browser. You should see JSON with `"ok":true`.

> *Anyone* means anyone who has the URL **and** the token. The sheet itself stays private.
> If the token leaks, run `rotateToken()` in the editor and update the phones.

When you change the script later, go to **Deploy → Manage deployments → ✎ → Version: New
version**. The URL stays the same.

### 3. Install the app

Build it yourself. You need JDK 17+ and the Android SDK, or just Android Studio:

```bash
cd shopping-list/android
./gradlew assembleRelease     # → app/build/outputs/apk/release/app-release.apk
```

Or open `shopping-list/android` in Android Studio and click **Run** with your phone connected.
Copy the APK to your phone and install it (you'll be asked to allow installs from that source).

The release build is signed with the debug key so it installs straight away, which is fine for
personal sideloading. If you ever publish it, set up a proper signing key first.

### 4. Connect

1. Open the app and paste the **web app URL** and the **token**, then enter your name.
2. Go to **⋮ → Settings → Share setup with your partner** and send them the link. When they tap
   it, the app opens with the details filled in. (If their messaging app doesn't make the link
   tappable, they can paste the whole link into the URL field.)

### 5. Connect your AI agents

See [`AGENTS.md`](AGENTS.md). Short version:

- **Claude (or another assistant) with a Google Sheets connector:** tell it to append rows to the
  `List` tab and leave `id` blank. There's a ready-to-paste instruction snippet at the bottom of
  `AGENTS.md`.
- **Any agent that can fetch URLs:** give it the URL and token. For example:
  `GET <URL>?token=<TOKEN>&action=add&item=Limes&quantity=4&by=Claude`.

## Development

```bash
# Backend logic, run against an in-memory fake of SpreadsheetApp (Node 18+)
node --test shopping-list/apps-script/test/code.test.js

# Android: unit tests (list logic, offline outbox, API client) and a Robolectric
# end-to-end/screenshot test that drives the real UI against a fake server
cd shopping-list/android && ./gradlew testDebugUnitTest
```

Layout:

```
apps-script/Code.gs           API + sheet logic (setup, normalisation, catalog learning)
apps-script/test/             Node tests with a fake Spreadsheet
android/app/src/main/java/com/sharedlist/shopping/
  data/        Models, SheetApi (OkHttp), SettingsStore (DataStore), ShoppingRepository (outbox + cache)
  domain/      ListLogic: suggestions, quick-entry parsing, optimistic op application, grouping
  ui/          Compose screens + ViewModel
AGENTS.md      Instructions for AI agents
```

## Limits and possible next steps

- Updates arrive by polling every 20 s rather than by push. That's plenty for two people.
  Each request takes Apps Script about 0.5–2 s, well within its free quotas for this kind of use.
- If two people edit the *same item* at the same moment, the last write wins.
- There's one list. Several lists (e.g. "Costco") could be added as extra tabs.
- The dependencies are pinned to stable late-2024 versions (AGP 8.7, Compose BOM 2024.12,
  targetSdk 35). Android Studio's upgrade assistant can move them forward. Publishing on Google
  Play would need a newer targetSdk.
- Possible additions: a home-screen widget, "running low" voice actions through an assistant,
  and an MCP server wrapping the API.
