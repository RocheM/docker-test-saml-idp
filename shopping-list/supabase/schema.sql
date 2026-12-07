-- Shared Shopping List — Supabase schema.
--
-- Paste into the Supabase SQL editor and run. Safe to re-run (it updates functions and
-- policies in place and never deletes data). Then run seed.sql once for the starting catalog.
--
-- Tables
--   items    the shopping list
--   catalog  everything ever added, with usual category/quantity and how often (powers prefill)
--
-- All of the list logic lives here, in triggers, so it behaves the same however a row arrives —
-- the app, an agent calling agent_api, the Claude Supabase connector running SQL, or someone
-- typing into the Table Editor:
--   * names are tidied ("  dragon   fruit" -> "Dragon fruit") or take the catalog's spelling
--   * a known item gets its category from the catalog
--   * adding something already unticked on the list updates that row instead of duplicating it
--   * every add (and rename) is learned into the catalog, so it keeps autocompleting forever
--
-- Access
--   * Signed-in users (you and your partner — create them under Authentication → Users and
--     turn off sign-ups) can read and change everything.
--   * Agents use agent_api(token, action, ...) with a per-agent token (see the end of the file).
--   * Anonymous requests can't read or change anything else.

create schema if not exists private;
revoke all on schema private from public;

-- ---------------------------------------------------------------------------
-- Name helpers
-- ---------------------------------------------------------------------------

-- Matching key: case- and whitespace-insensitive.
create or replace function public.norm_name(t text) returns text
language sql immutable parallel safe set search_path = '' as $$
  select lower(regexp_replace(btrim(coalesce(t, '')), '\s+', ' ', 'g'))
$$;

-- "  dragon   fruit" -> "Dragon fruit"
create or replace function public.tidy_name(t text) returns text
language sql immutable parallel safe set search_path = '' as $$
  select upper(left(x, 1)) || substr(x, 2)
  from (select regexp_replace(btrim(coalesce(t, '')), '\s+', ' ', 'g') as x) s
$$;

-- ---------------------------------------------------------------------------
-- Tables
-- ---------------------------------------------------------------------------

create table if not exists public.catalog (
  id               bigint generated always as identity primary key,
  item             text not null check (btrim(item) <> ''),
  category         text not null default '',
  default_quantity text not null default '',
  times_added      integer not null default 0,
  last_added       timestamptz,
  name_key         text generated always as (public.norm_name(item)) stored,
  constraint catalog_name_key unique (name_key)
);

create table if not exists public.items (
  id        uuid primary key default gen_random_uuid(),
  item      text not null check (btrim(item) <> ''),
  quantity  text not null default '',
  category  text not null default '',
  notes     text not null default '',
  added_by  text not null default '',
  added_at  timestamptz not null default now(),
  done      boolean not null default false,
  done_at   timestamptz,
  name_key  text generated always as (public.norm_name(item)) stored
);
create index if not exists items_open_name_idx on public.items (name_key) where not done;

create table if not exists private.agent_tokens (
  token      text primary key default replace(gen_random_uuid()::text || gen_random_uuid()::text, '-', ''),
  name       text not null,
  created_at timestamptz not null default now()
);

create table if not exists private.keepalive (
  id        int primary key,
  pinged_at timestamptz
);
insert into private.keepalive values (1, now()) on conflict do nothing;

-- ---------------------------------------------------------------------------
-- Catalog learning
-- ---------------------------------------------------------------------------

create or replace function private.learn(p_item text, p_category text, p_quantity text) returns void
language sql security definer set search_path = '' as $$
  insert into public.catalog as c (item, category, default_quantity, times_added, last_added)
  values (p_item, coalesce(p_category, ''), coalesce(p_quantity, ''), 1, now())
  on conflict (name_key) do update set
    times_added      = c.times_added + 1,
    last_added       = now(),
    category         = case when excluded.category <> '' then excluded.category else c.category end,
    default_quantity = case when excluded.default_quantity <> '' then excluded.default_quantity else c.default_quantity end;
$$;

-- ---------------------------------------------------------------------------
-- Triggers on items
-- ---------------------------------------------------------------------------

create or replace function private.items_before_insert() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  known public.catalog;
  open_id uuid;
begin
  new.item     := btrim(coalesce(new.item, ''));
  new.quantity := btrim(coalesce(new.quantity, ''));
  new.category := btrim(coalesce(new.category, ''));
  new.notes    := btrim(coalesce(new.notes, ''));
  new.added_by := btrim(coalesce(new.added_by, ''));
  new.done     := coalesce(new.done, false);
  new.added_at := coalesce(new.added_at, now());
  new.id       := coalesce(new.id, gen_random_uuid());
  if new.item = '' then
    raise exception 'item is required' using errcode = '22023';
  end if;

  -- Retried requests are safe: an id we already have is a no-op.
  if exists (select 1 from public.items i where i.id = new.id) then
    return null;
  end if;

  -- Don't duplicate something already unticked on the list: update it instead.
  if not new.done then
    select i.id into open_id from public.items i
    where i.name_key = public.norm_name(new.item) and not i.done
    order by i.added_at limit 1;
    if found then
      update public.items i set
        quantity = case when new.quantity <> '' then new.quantity else i.quantity end,
        category = case when new.category <> '' then new.category else i.category end,
        notes    = case
                     when new.notes = '' then i.notes
                     when i.notes = '' or i.notes = new.notes then new.notes
                     else i.notes || '; ' || new.notes
                   end
      where i.id = open_id;
      return null;
    end if;
  end if;

  -- Known items take the catalog's spelling and category; new ones are tidied.
  select * into known from public.catalog c where c.name_key = public.norm_name(new.item);
  if found then
    new.item := known.item;
    if new.category = '' then new.category := known.category; end if;
  else
    new.item := public.tidy_name(new.item);
  end if;
  if new.done and new.done_at is null then new.done_at := now(); end if;
  return new;
end $$;

create or replace function private.items_after_insert() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  perform private.learn(new.item, new.category, new.quantity);
  return null;
end $$;

create or replace function private.items_before_update() returns trigger
language plpgsql security definer set search_path = '' as $$
declare
  known public.catalog;
begin
  new.item     := btrim(coalesce(new.item, ''));
  new.quantity := btrim(coalesce(new.quantity, ''));
  new.category := btrim(coalesce(new.category, ''));
  new.notes    := btrim(coalesce(new.notes, ''));
  new.added_by := btrim(coalesce(new.added_by, ''));
  new.done     := coalesce(new.done, false);
  if new.item = '' then new.item := old.item; end if;

  -- A rename takes the catalog's spelling/category if the new name is known, else is tidied.
  if public.norm_name(new.item) <> public.norm_name(old.item) then
    select * into known from public.catalog c where c.name_key = public.norm_name(new.item);
    if found then
      new.item := known.item;
      if new.category = '' then new.category := known.category; end if;
    else
      new.item := public.tidy_name(new.item);
    end if;
  end if;

  if new.done is distinct from old.done then
    new.done_at := case when new.done then now() else null end;
  end if;
  return new;
end $$;

create or replace function private.items_after_update() returns trigger
language plpgsql security definer set search_path = '' as $$
begin
  if public.norm_name(new.item) <> public.norm_name(old.item) then
    -- Renamed: learn the new name so it autocompletes too.
    perform private.learn(new.item, new.category, new.quantity);
  elsif new.category <> old.category and new.category <> '' then
    -- Re-categorised: remember it for next time.
    update public.catalog c set category = new.category where c.name_key = new.name_key;
  end if;
  return null;
end $$;

drop trigger if exists items_before_insert on public.items;
create trigger items_before_insert before insert on public.items
  for each row execute function private.items_before_insert();
drop trigger if exists items_after_insert on public.items;
create trigger items_after_insert after insert on public.items
  for each row execute function private.items_after_insert();
drop trigger if exists items_before_update on public.items;
create trigger items_before_update before update on public.items
  for each row execute function private.items_before_update();
drop trigger if exists items_after_update on public.items;
create trigger items_after_update after update on public.items
  for each row execute function private.items_after_update();

-- Catalog names are tidied too (e.g. rows typed into the Table Editor).
create or replace function private.catalog_tidy() returns trigger
language plpgsql set search_path = '' as $$
begin
  new.item := public.tidy_name(new.item);
  new.category := btrim(coalesce(new.category, ''));
  new.default_quantity := btrim(coalesce(new.default_quantity, ''));
  new.times_added := coalesce(new.times_added, 0);
  return new;
end $$;
drop trigger if exists catalog_tidy on public.catalog;
create trigger catalog_tidy before insert or update on public.catalog
  for each row execute function private.catalog_tidy();

-- ---------------------------------------------------------------------------
-- Row level security: signed-in household members can do everything; anon nothing.
-- ---------------------------------------------------------------------------

alter table public.items enable row level security;
alter table public.catalog enable row level security;

drop policy if exists "household members" on public.items;
create policy "household members" on public.items for all to authenticated using (true) with check (true);
drop policy if exists "household members" on public.catalog;
create policy "household members" on public.catalog for all to authenticated using (true) with check (true);

-- Live updates for the app.
do $$
begin
  if exists (select 1 from pg_publication where pubname = 'supabase_realtime') then
    begin
      alter publication supabase_realtime add table public.items;
    exception when duplicate_object then null;
    end;
    begin
      alter publication supabase_realtime add table public.catalog;
    exception when duplicate_object then null;
    end;
  end if;
end $$;

-- ---------------------------------------------------------------------------
-- RPC functions used by the app (run as the signed-in user, so RLS applies).
-- Each returns {"ok": true, ...} or {"ok": false, "code": ..., "error": ...}.
-- ---------------------------------------------------------------------------

create or replace function public.item_json(i public.items) returns jsonb
language sql stable set search_path = '' as $$
  select to_jsonb(i) - 'name_key'
$$;

create or replace function public.list_state() returns jsonb
language sql stable set search_path = '' as $$
  select jsonb_build_object(
    'ok', true,
    'items', coalesce((select jsonb_agg(public.item_json(i) order by i.added_at) from public.items i), '[]'::jsonb),
    'catalog', coalesce((select jsonb_agg(to_jsonb(c) - 'name_key' - 'id' order by c.times_added desc, c.item)
                         from public.catalog c), '[]'::jsonb),
    'server_time', now()
  )
$$;

create or replace function public.add_item(
  p_id uuid default null,
  p_item text default null,
  p_quantity text default '',
  p_category text default '',
  p_notes text default '',
  p_added_by text default ''
) returns jsonb
language plpgsql set search_path = '' as $$
declare
  r public.items;
  merged boolean := false;
begin
  if btrim(coalesce(p_item, '')) = '' then
    return jsonb_build_object('ok', false, 'code', 'bad_request', 'error', 'item is required');
  end if;
  insert into public.items (id, item, quantity, category, notes, added_by)
  values (coalesce(p_id, gen_random_uuid()), p_item, p_quantity, p_category, p_notes, p_added_by)
  returning * into r;
  if r.id is null then
    -- The trigger skipped the insert: a retry of an add we already have, or a merge.
    select * into r from public.items i where i.id = p_id;
    if not found then
      select * into r from public.items i
      where i.name_key = public.norm_name(p_item) and not i.done
      order by i.added_at limit 1;
      merged := found;
    end if;
  end if;
  return jsonb_build_object('ok', true, 'item', public.item_json(r), 'merged', merged);
end $$;

create or replace function public.update_item(
  p_id uuid,
  p_item text default null,
  p_quantity text default null,
  p_category text default null,
  p_notes text default null,
  p_done boolean default null
) returns jsonb
language plpgsql set search_path = '' as $$
declare
  r public.items;
begin
  update public.items i set
    item     = coalesce(p_item, i.item),
    quantity = coalesce(p_quantity, i.quantity),
    category = coalesce(p_category, i.category),
    notes    = coalesce(p_notes, i.notes),
    done     = coalesce(p_done, i.done)
  where i.id = p_id
  returning * into r;
  if not found then
    return jsonb_build_object('ok', false, 'code', 'not_found', 'error', 'No item with id ' || coalesce(p_id::text, 'null'));
  end if;
  return jsonb_build_object('ok', true, 'item', public.item_json(r));
end $$;

create or replace function public.delete_item(p_id uuid) returns jsonb
language plpgsql set search_path = '' as $$
declare n int;
begin
  delete from public.items i where i.id = p_id;
  get diagnostics n = row_count;
  return jsonb_build_object('ok', true, 'deleted', n);
end $$;

create or replace function public.clear_done() returns jsonb
language plpgsql set search_path = '' as $$
declare n int;
begin
  delete from public.items i where i.done;
  get diagnostics n = row_count;
  return jsonb_build_object('ok', true, 'deleted', n);
end $$;

create or replace function public.forget_item(p_item text) returns jsonb
language plpgsql set search_path = '' as $$
declare n int;
begin
  delete from public.catalog c where c.name_key = public.norm_name(p_item);
  get diagnostics n = row_count;
  return jsonb_build_object('ok', true, 'removed', n > 0);
end $$;

-- ---------------------------------------------------------------------------
-- Agent API: POST /rest/v1/rpc/agent_api {"token": "...", "action": "add", "item": "Limes", ...}
-- Runs with elevated rights after checking the token; added_by defaults to the token's name.
-- ---------------------------------------------------------------------------

-- "2 milk", "milk x2", "500g flour" -> (item, quantity)
create or replace function private.parse_quick(t text, out item text, out quantity text)
language plpgsql immutable set search_path = '' as $$
declare
  s text := btrim(regexp_replace(btrim(coalesce(t, '')), '^[-•*]\s*', ''));
  m text[];
begin
  m := regexp_match(s, '^(\d+(?:[.,]\d+)?\s*(?:x|kg|g|l|ml|pk|pack|packs|pcs|tins?|cans?|bottles?)?)\s+(.+)$', 'i');
  if m is not null then
    item := btrim(m[2]);
    quantity := btrim(regexp_replace(m[1], '\s*x$', '', 'i'));
    return;
  end if;
  m := regexp_match(s, '^(.+?)\s+x\s*(\d+)$', 'i');
  if m is not null then
    item := btrim(m[1]);
    quantity := m[2];
    return;
  end if;
  item := s;
  quantity := '';
end $$;

create or replace function public.agent_api(
  token text,
  action text default 'list',
  item text default null,
  quantity text default null,
  category text default null,
  notes text default null,
  added_by text default null,
  id uuid default null,
  done boolean default null,
  items jsonb default null,
  q text default null
) returns jsonb
language plpgsql security definer set search_path = '' as $$
#variable_conflict use_column
declare
  agent text;
  who text;
  el jsonb;
  parsed record;
  results jsonb := '[]'::jsonb;
  target uuid;
  res jsonb;
begin
  select t.name into agent from private.agent_tokens t where t.token = agent_api.token;
  if agent is null then
    return jsonb_build_object('ok', false, 'code', 'unauthorized', 'error', 'Missing or wrong token');
  end if;
  who := coalesce(nullif(btrim(agent_api.added_by), ''), agent);

  case agent_api.action
    when 'list' then
      return public.list_state();

    when 'suggest' then
      return jsonb_build_object('ok', true, 'suggestions', coalesce((
        select jsonb_agg(s.j) from (
          select to_jsonb(c) - 'name_key' - 'id' as j
          from public.catalog c
          where c.name_key like '%' || public.norm_name(agent_api.q) || '%'
          order by c.times_added desc, c.item
          limit 10) s), '[]'::jsonb));

    when 'add' then
      return public.add_item(agent_api.id, agent_api.item, coalesce(agent_api.quantity, ''),
        coalesce(agent_api.category, ''), coalesce(agent_api.notes, ''), who);

    when 'addMany' then
      if agent_api.items is null then
        return jsonb_build_object('ok', false, 'code', 'bad_request', 'error', 'items must be a non-empty list');
      end if;
      if jsonb_typeof(agent_api.items) = 'string' then
        -- "2 lemons, flour, milk x3"
        for parsed in
          select (private.parse_quick(x)).* from regexp_split_to_table(agent_api.items #>> '{}', '[\n,;]+') x
        loop
          continue when parsed.item = '';
          results := results || jsonb_build_array(public.add_item(null, parsed.item, parsed.quantity, '', '', who));
        end loop;
      else
        for el in select * from jsonb_array_elements(agent_api.items) loop
          if jsonb_typeof(el) = 'string' then
            parsed := private.parse_quick(el #>> '{}');
            continue when parsed.item = '';
            results := results || jsonb_build_array(public.add_item(null, parsed.item, parsed.quantity, '', '', who));
          else
            results := results || jsonb_build_array(public.add_item(
              null, el ->> 'item', coalesce(el ->> 'quantity', ''), coalesce(el ->> 'category', ''),
              coalesce(el ->> 'notes', ''), coalesce(nullif(el ->> 'added_by', ''), who)));
          end if;
        end loop;
      end if;
      return jsonb_build_object('ok', true, 'results', results);

    when 'check' then
      select i.id into target from public.items i
      where i.name_key = public.norm_name(agent_api.item) and not i.done
      order by i.added_at limit 1;
      if target is null then
        return jsonb_build_object('ok', false, 'code', 'not_found', 'error', 'No unticked item named "' || coalesce(agent_api.item, '') || '"');
      end if;
      return public.update_item(target, p_done => true);

    when 'setDone' then
      return public.update_item(agent_api.id, p_done => coalesce(agent_api.done, true));

    when 'update' then
      return public.update_item(agent_api.id, agent_api.item, agent_api.quantity, agent_api.category,
        agent_api.notes, agent_api.done);

    when 'delete' then
      return public.delete_item(agent_api.id);

    when 'clearDone' then
      return public.clear_done();

    when 'forget' then
      return public.forget_item(agent_api.item);

    else
      return jsonb_build_object('ok', false, 'code', 'bad_request', 'error',
        'Unknown action: ' || coalesce(agent_api.action, '') ||
        '. Valid: list, suggest, add, addMany, check, setDone, update, delete, clearDone, forget');
  end case;
end $$;

-- Keep-alive for the free plan (projects pause after a week without database activity).
-- Call daily: POST /rest/v1/rpc/ping with just the publishable key.
create or replace function public.ping() returns timestamptz
language sql security definer set search_path = '' as $$
  update private.keepalive set pinged_at = now() where id = 1 returning pinged_at;
$$;

-- ---------------------------------------------------------------------------
-- Permissions. Supabase lets anon/authenticated execute new functions by default; lock down.
-- ---------------------------------------------------------------------------

revoke all on all functions in schema private from public, anon, authenticated;

revoke execute on function public.list_state(), public.add_item(uuid, text, text, text, text, text),
  public.update_item(uuid, text, text, text, text, boolean), public.delete_item(uuid),
  public.clear_done(), public.forget_item(text), public.item_json(public.items)
  from public, anon;
grant execute on function public.list_state(), public.add_item(uuid, text, text, text, text, text),
  public.update_item(uuid, text, text, text, text, boolean), public.delete_item(uuid),
  public.clear_done(), public.forget_item(text), public.item_json(public.items)
  to authenticated;

revoke execute on function public.agent_api(text, text, text, text, text, text, text, uuid, boolean, jsonb, text),
  public.ping() from public;
grant execute on function public.agent_api(text, text, text, text, text, text, text, uuid, boolean, jsonb, text),
  public.ping() to anon, authenticated;

-- ---------------------------------------------------------------------------
-- Agent tokens. Create one per agent (its name becomes added_by), e.g.:
--   insert into private.agent_tokens (name) values ('Claude') returning token;
-- List:   select name, token from private.agent_tokens;
-- Revoke: delete from private.agent_tokens where name = 'Claude';
-- ---------------------------------------------------------------------------
