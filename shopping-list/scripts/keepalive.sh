#!/usr/bin/env sh
# Keeps a free Supabase project from pausing (it pauses after 7 days without activity).
# Run once a day, e.g. from cron:
#   17 9 * * * SUPABASE_URL=https://abcdefghijkl.supabase.co SUPABASE_KEY=sb_publishable_xxx /path/to/keepalive.sh
# Or put the two variables in ~/.config/shopping-list.env (one VAR=value per line).
set -eu

[ -f "${HOME:-}/.config/shopping-list.env" ] && . "$HOME/.config/shopping-list.env"
: "${SUPABASE_URL:?Set SUPABASE_URL to the project URL}"
: "${SUPABASE_KEY:?Set SUPABASE_KEY to the publishable key}"

for attempt in 1 2 3; do
  if out=$(curl -fsS --max-time 30 -X POST "${SUPABASE_URL%/}/rest/v1/rpc/ping" \
      -H "apikey: $SUPABASE_KEY" -H 'Content-Type: application/json' -d '{}'); then
    echo "$(date -u +%FT%TZ) ok $out"
    exit 0
  fi
  sleep $((attempt * 60))
done
echo "$(date -u +%FT%TZ) ping failed: is the project paused? Restore it from the Supabase dashboard." >&2
exit 1
