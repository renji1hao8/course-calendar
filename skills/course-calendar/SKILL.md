---
name: course-calendar
description: Use for querying or changing events in an explicitly connected Course Calendar Android app, including course deadlines and personal reminders. Covers CLI or OpenAPI access, deduplication, UTC offsets, and checking phone receipts. Not for other calendar providers or installing QQ listeners.
---

# Course Calendar

Use `python service/calendar_cli.py` from the project's checkout on a configured host. Provide the configured origin in `COURSE_CALENDAR_URL` and the configured bearer in `COURSE_CALENDAR_TOKEN` through the environment, not chat, commits, logs, or command arguments. If the server only exposes a phone endpoint, it can fetch/sync but cannot write; run admin operations on the server or through an authorized loopback tunnel.

- Query first: `list`, `list --id EVENT_UUID`, or `list --cursor N`. Every command returns JSON; a full snapshot carries a cursor, and an old cursor may return a new snapshot.
- Create: `add "Example" --at 2030-02-06T17:00:00+08:00 --key REQUEST_ID`. Use a stable, unique key for the user's request and reuse it only for an identical retry. Use `--ring` only for an explicitly requested audible alarm.
- Reschedule: `reschedule EVENT_UUID --revision N --at ISO_TIME --key REQUEST_ID`. Change the existing event instead of creating a second copy.
- Finish or cancel: `done EVENT_UUID --revision N --key REQUEST_ID` or `cancel EVENT_UUID --revision N --key REQUEST_ID`. Do not clear anyone's local completion archive via the API; it is a phone setting.
- Read back and report the saved user-facing time. `receipts EVENT_UUID` shows phone acknowledgements; a server write is not proof that the phone synced or fired a reminder.

Use an explicit offset. For an unspecified time, use a visibly tentative time only when that fits the request; otherwise clarify. On conflict, reread the event and confirm your intended change still applies; do not rewrite using a newer revision blindly. On a network failure, do not claim the operation succeeded. If shell access is unavailable, the same contract is in `service/openapi.json`.
