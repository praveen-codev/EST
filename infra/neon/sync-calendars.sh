#!/usr/bin/env bash
# Headless calendar sync for an external scheduler (see infra/neon/README.md).
# Exit codes: 0 ok, 1 error, 2 refused, 3 some identities failed.
set -euo pipefail

export EST_SYNC_TRACK="${EST_SYNC_TRACK:-prod}"
case "$EST_SYNC_TRACK" in
  prod) db_url=EST_PROD_DATABASE_URL ;;
  calendar-sandbox) db_url=EST_CALENDAR_SANDBOX_DATABASE_URL ;;
  *) echo "EST_SYNC_TRACK must be prod or calendar-sandbox" >&2; exit 2 ;;
esac

missing=()
for name in "$db_url" EST_CRYPTO_KEY GOOGLE_CLIENT_ID GOOGLE_CLIENT_SECRET; do
  [[ -n "${!name:-}" ]] || missing+=("$name")
done
if (( ${#missing[@]} )); then
  echo "Missing required environment: ${missing[*]}" >&2
  exit 1
fi

export SPRING_PROFILES_ACTIVE="$EST_SYNC_TRACK"
exec "$(dirname "${BASH_SOURCE[0]}")/run-job.sh" com.cognition.est.calendar.CalendarSyncJob
