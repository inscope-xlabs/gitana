# Gitana agent messaging implementation plan

Revision 2, 25 December 2026. Code read at `main` commit `a753c05`.

## 1. Goal

An agent doing a normal task can notify the operator, ask a question or ask for a decision, and receive the answer. It works for every agent class, through both Tool Bridge and Build Branch, with one message format.

| Route | Agent class | How a message travels |
| --- | --- | --- |
| Loopback | A, on the same phone | HTTP call to `127.0.0.1:18765` |
| Relay | A remote, B | HTTPS GET link through the user’s own gateway |
| Paste or share | C | Text block the operator pastes or shares into Gitana |

All routes must work before the Play video is recorded.

## 2. Where things stand

PR #152 is merged. `main` has:

- `MessageService`, in memory, owned by a bridge session.
- `POST /api/v1/messages` and `GET /api/v1/messages/{id}` on the loopback listener.
- Notifications with choice buttons and a reply field.
- Messaging calls in the local session handover, `docs/agent-messaging-api.md` and tests.

No phone test of it has been reported.

It differs from this plan:

- It uses a `kind` request body and generated IDs, not the schema in section 3.
- It needs a bridge session.
- There is no Build Branch or relay route.
- The local handover does not give the agent the address and port.
- It refuses a message when notifications are not permitted.

## 3. Message format

Every route carries the same JSON, checked by one validator.

Request:

```json
{"v":1,"messages":[
  {"ref":"n1","code":"NOTE","severity":"info","text":"Build finished."},
  {"ref":"q1","code":"ASK","text":"What should the pull request title be?"},
  {"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Continue with the change?"}
]}
```

Reply:

```json
{"v":1,"replies":[{"ref":"d1","status":"answered","answer":"Yes"}]}
```

Error:

```json
{"v":1,"error":{"code":"VALIDATION_FAILED","ref":"d1","message":"choices must hold 2 or 3 items"}}
```

| Field | Rule |
| --- | --- |
| `v` | The number 1 |
| `messages` | 1 to 3 items |
| `ref` | 1 to 12 letters or digits, chosen by the agent, unique for that sender |
| `code` | `NOTE`, `ASK` or `DECIDE` |
| `text` | 1 to 500 characters |
| `severity` | Required for `NOTE` only: `info`, `warning` or `error` |
| `choices` | Required for `DECIDE` only: 2 or 3 distinct strings of 1 to 20 characters |
| `status` | `pending`, `answered`, `dismissed`, `expired` or `delivered` (notices) |
| `answer` | Present only when `answered`; at most 1,000 characters |

Error codes are `VALIDATION_FAILED`, `RATE_LIMITED`, `FORBIDDEN`, `NOT_FOUND` and `INTERNAL`. `ref` is omitted when the error is not about one message.

## 4. Rules for every route

- Reject unknown fields, wrong types and repeated keys.
- A request is all or nothing. If any message is invalid or would pass a limit, create none.
- The same `ref` with the same content returns the current status and posts nothing new. With different content it is rejected.
- A sender may have 3 pending messages and send 6 per minute. Each message counts.
- A sender reads only its own messages. Anyone else gets `NOT_FOUND`.
- An answer is data. It never approves a write or changes a task.
- Never log message or answer text.
- Notifications stay as built: channel `gitana_agent_messages`, one button per choice, a reply field for questions, a one-time action token and private lock-screen visibility.

## 5. Milestones

One pull request each, in this order. Work from `main`, follow `docs/Coding Standards.md`, and do not merge your own pull requests.

| Milestone | Contents | Classes served |
| --- | --- | --- |
| 1 | Shared format and validator, applied to loopback | A on the same phone |
| 2 | Build Branch paste and share route | C |
| 3 | Messaging without a bridge session | A on the same phone, either module |
| 4 | Relay route | A remote, B |
| 5 | In-app gateway setup | Every user’s own gateway |

### 5.1 Milestone 1: shared format

- Add a `messaging` package to `:task:contract` with the models and validator. `bridge:core` and `bbranch` already depend on that module. Keep it pure Kotlin.
- Move the strict JSON check from `bridge/local` (`StrictJson`) into that package and reuse it.
- Key `MessageService` on an owner ID and the agent’s `ref`. Keep generated IDs internal, for notifications.
- `POST /api/v1/messages` takes the request object and returns the reply object with HTTP 202. `GET /api/v1/messages/{ref}` returns the reply object for that message. Errors keep their HTTP status and carry the error object.
- In the local handover, give the address and port and show the new format.
- Update `docs/agent-messaging-api.md` and the tests.

Done when:

- [ ] Validator tests cover each code, each rejection, a repeated `ref` and each limit.
- [ ] Route tests cover all three codes, a missing bearer and an unknown `ref`.
- [ ] **Build Debug APK**, unit tests and lint pass.
- [ ] On a phone, an agent given only the handover sends each code and reads the answers.

### 5.2 Milestone 2: Build Branch route

The agent replies with a block during a normal task. The operator pastes or shares it into Gitana. That action is the authorisation, so no credential is needed. The first line carries the `task_id` of the handoff.

```text
--- BEGIN GITANA MESSAGES v1 <task_id> ---
{"v":1,"messages":[{"ref":"d1","code":"DECIDE","choices":["Yes","No"],"text":"Continue with the change?"}]}
--- END GITANA MESSAGES v1 ---
```

The operator answers, taps **Copy replies** and pastes the result back to the agent.

```text
--- BEGIN GITANA REPLIES v1 <task_id> ---
{"v":1,"replies":[{"ref":"d1","status":"answered","answer":"Yes"}]}
--- END GITANA REPLIES v1 ---
```

- `bbranch`: detect the message header in pasted and shared text before delivery parsing. Reject an unknown `task_id`.
- `bbranch`: define an `AgentMessagePort` interface. Do not add a dependency on the bridge modules.
- `app`: implement the port over `MessageService`. The owner is the task.
- `bbranch`: show pending messages on the task screen with answer controls, as well as notifying. On error, offer the error object to copy.
- Without notification permission, accept the block and show it in the app.
- These messages last 24 hours and survive an app restart. Add a storage port; loopback messages may stay in memory.
- `AgentHandoffPromptBuilder`: add the format to the prompts for agents that reply by paste. The text-agent prompt now says to reply with the delivery envelope and nothing else; also allow a message block when an answer is needed before delivering.

Done when:

- [ ] Delivery text is handled exactly as before.
- [ ] A web chat agent, given an ordinary task with one choice left open, asks using only what the handoff told it.
- [ ] On a phone, the copied reply lets that agent finish the task.

### 5.3 Milestone 3: no bridge session needed

- Add a messaging credential that can send messages and read its own answers, and nothing else. It gives no GitHub access.
- A Build Branch task or a bridge session can issue one. The operator can revoke it.
- The message routes accept it or a bridge session bearer.
- It ends with its task or session, or on revocation, and its messages are removed.
- Store only a verifier. Never log it or write it into any file that is committed to the repository.
- The operator copies it from the task screen with the address and format. The bridge service must be running, and the screen says so.

Done when:

- [ ] An agent on the phone, working on a Build Branch task with no bridge session, sends a question and reads the answer.
- [ ] A revoked or ended credential is refused, and it cannot call any other route.

### 5.4 Milestone 4: relay

The relay only accepts GET links. The Worker forwards them, and the phone validates.

| Command | Parameters, in order | Result |
| --- | --- | --- |
| `cmd=msg` | `body`, `seq` | Reply object |
| `cmd=reply` | `ref`, `seq` | Reply object |

- `body` is a percent-encoded request object holding one message.
- Add both commands to `COMMAND_SPECS` in `relay/worker/src/form.ts` and handle them in `RelayNavigationAdapter.kt`, following `docs/x31/relay-adapter-design.md` for sequence numbers, capability links and retries.
- It must work from a bridge session and from a messaging credential alone.
- The whole URL may not exceed 900 characters. Tell agents to keep relay text under 300 characters and test the longest case.
- Return at once. The relay waits only 30 seconds, so the agent polls with `reply`.

Before building, check that the chosen agent can open a link it composed itself, using an existing navigation command on a live session. If it cannot, it can’t use this route as designed; report that before going further.

Done when:

- [ ] Worker and adapter tests cover `msg`, `reply` and a repeated link.
- [ ] A remote agent asks a question during a task and reads the answer while Gitana is in the background.

### 5.5 Milestone 5: in-app gateway setup

Each user installs and owns a gateway. No gateway is shared. Add a **Gateways** section in Setup with status, install, update and remove for Tool Bridge and for Messaging. Both can run in one Worker per user.

User steps: create a Cloudflare account; create an API token limited to that account, with Workers Scripts edit and Workers KV Storage edit; paste it into Gitana and tap **Install**.

The app then:

1. Verifies the token and picks the account.
2. Reads the account’s `workers.dev` subdomain, or helps the user create one.
3. Finds or creates the KV namespaces for devices and capabilities.
4. Uploads the Worker script with its bindings and Durable Object migration.
5. Enables the script on `workers.dev`.
6. Generates the device secret and writes only its verifier to KV.
7. Saves the relay settings, calls `/gitana/health` and connects.

Rules:

- Bundle the Worker in the app, built by CI from `relay/worker`, without the push broker routes or `GRANT_REGISTRY`. Do not download code at run time.
- Do not keep or log the Cloudflare token. Never log the device secret.
- Running setup twice is safe. Never overwrite a Worker that Gitana did not create without asking.
- Show which step failed and Cloudflare’s error.
- Keep the registration workflow for development only.

Cloudflare documents the [script upload](https://developers.cloudflare.com/workers/configuration/multipart-upload-metadata/) and the [`workers.dev` switch](https://developers.cloudflare.com/api/resources/workers/subresources/scripts/subresources/subdomain/methods/create). The full sequence has not been tried. Confirm the token permissions and migration fields on a fresh account first.

Done when:

- [ ] Installer tests use a fake Cloudflare API, including each failing step and a second run.
- [ ] A fresh account is set up from the phone alone, and a remote agent’s question arrives.

## 6. Video and resubmission

The video shows why the app needs the foreground service, so it uses a Class A or B agent on the relay. The paste route does not use the service.

1. Show the installed gateway in Setup.
2. Tap **Start bridge** and show the ongoing notification.
3. Press Home and give the agent its session link and a normal task.
4. The agent asks for a decision; tap a choice on the notification.
5. The agent asks a question; type the reply. It then sends a completion notice.
6. Tap **Stop Bridge**.

Keep links, tokens and secrets off screen.

To resubmit:

1. Run the **Build Release APK** workflow on the reviewed `main`. It sets a higher version code and produces the `.aab`.
2. Test that build on the phone, then record the video with it and upload it to Play.
3. Declaration text: “The user starts the bridge so that a connected AI agent can send requests, questions and notices while the user is in another app. The user can stop it at any time.”
4. In app access notes, say that messages come from an external agent the user connects, and that the relay needs the user’s own Cloudflare account.
5. Check that the privacy policy and Data safety answers cover agent text and replies passing through the app.

Left out of this plan: survey forms, delivery while the bridge is stopped, and long-term message history.
