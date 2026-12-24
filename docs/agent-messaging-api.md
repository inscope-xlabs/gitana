# Agent messaging API (loopback)

Milestone 1: same-device agents can post notices, decisions and questions to the operator and poll for answers.

Authentication: session bearer (same as tool routes). Only the session that posted a message can read it.

## POST /api/v1/messages

Creates a message and posts a notification. Returns HTTP 202.

### Notice

```bash
curl -sS -X POST http://127.0.0.1:PORT/api/v1/messages \
  -H "Authorization: Bearer $SESSION_BEARER" \
  -H "Content-Type: application/json" \
  -d '{"kind":"notice","text":"Task complete.","severity":"info"}'
```

Response:

```json
{"id":"msg_…","status":"delivered"}
```

`severity` is optional (`info`, `warning`, or `error`; default `info`).

### Decision

```bash
curl -sS -X POST http://127.0.0.1:PORT/api/v1/messages \
  -H "Authorization: Bearer $SESSION_BEARER" \
  -H "Content-Type: application/json" \
  -d '{"kind":"decision","text":"Merge this branch?","choices":["Yes","No"]}'
```

Response:

```json
{"id":"msg_…","status":"pending"}
```

`choices` must be 2 or 3 distinct strings of 1–20 characters.

### Question

```bash
curl -sS -X POST http://127.0.0.1:PORT/api/v1/messages \
  -H "Authorization: Bearer $SESSION_BEARER" \
  -H "Content-Type: application/json" \
  -d '{"kind":"question","text":"What should the PR title be?"}'
```

Response:

```json
{"id":"msg_…","status":"pending"}
```

## GET /api/v1/messages/{id}

Poll until the status is no longer `pending`.

```bash
curl -sS http://127.0.0.1:PORT/api/v1/messages/msg_… \
  -H "Authorization: Bearer $SESSION_BEARER"
```

While pending:

```json
{"id":"msg_…","status":"pending"}
```

After the operator answers:

```json
{"id":"msg_…","status":"answered","answer":"Yes"}
```

Other terminal statuses: `dismissed`, `expired`, `delivered` (notices only).

An unknown id or a message from another session returns `NOT_FOUND`.

## Limits

- Text: 1–500 characters.
- Reply: truncated at 1,000 characters.
- Expiry: 10 minutes.
- At most 3 pending messages per session.
- At most 6 creates per minute per session.
- Notifications must be permitted; otherwise the POST is rejected.
