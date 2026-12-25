# Agent messaging API (loopback)

Shared format (plan revision 2, Milestone 1). Authentication: session bearer.

Base URL for a local session: `http://127.0.0.1:18765` (port is in the session handover).

## POST /api/v1/messages

Batch create. Returns HTTP 202 and a reply object.

```bash
curl -sS -X POST http://127.0.0.1:18765/api/v1/messages \
  -H "Authorization: Bearer $SESSION_BEARER" \
  -H "Content-Type: application/json" \
  -d '{"v":1,"messages":[
    {"ref":"n1","code":"NOTE","severity":"info","text":"Build finished."},
    {"ref":"q1","code":"ASK","text":"What should the pull request title be?"},
    {"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Continue?"}
  ]}'
```

Response:

```json
{"v":1,"replies":[
  {"ref":"n1","status":"delivered"},
  {"ref":"q1","status":"pending"},
  {"ref":"d1","status":"pending"}
]}
```

## GET /api/v1/messages/{ref}

Poll one message by the agent-chosen `ref`.

```bash
curl -sS http://127.0.0.1:18765/api/v1/messages/d1 \
  -H "Authorization: Bearer $SESSION_BEARER"
```

After an answer:

```json
{"v":1,"replies":[{"ref":"d1","status":"answered","answer":"Yes"}]}
```

Unknown `ref` or another sender’s message returns:

```json
{"v":1,"error":{"code":"NOT_FOUND","message":"Unknown ref."}}
```

## Limits

- Batch size 1–3; `ref` 1–12 alphanumeric; text 1–500 characters
- At most 3 pending per sender; 6 creates per minute
- Expiry 10 minutes
- Same `ref` + same content is idempotent; different content is rejected

## Build Branch (paste or share)

An agent that replies by paste sends the same request inside a block that names its task:

```text
--- BEGIN GITANA MESSAGES v1 <task_id> ---
{"v":1,"messages":[{"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Continue?"}]}
--- END GITANA MESSAGES v1 ---
```

The operator shares it into Gitana, or opens the task and taps **Paste agent message**, answers, then
taps **Copy replies** and pastes the result back to the agent. No credential or bridge session is
needed. These messages last 24 hours and survive an app restart.
