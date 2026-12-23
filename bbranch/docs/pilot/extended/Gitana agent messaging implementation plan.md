# Gitana agent messaging implementation plan

Dec 23, 2026 · @Douglas John

## 1. Goal and scope

An agent in a live Tool Bridge session sends notices, decisions and questions to the operator and collects the answers, over the user’s own relay. Each Gitana user installs and owns their gateway from the app. No gateway is shared between users.

For the implementing agent: work in `inscope-xlabs/gitana` from `main` (read at commit `399549e`), follow `docs/Coding Standards.md`, and do not merge your own pull requests. Deliver Milestones 1 to 3 as three pull requests, in order.

| Milestone | Contents | Classes served |
| --- | --- | --- |
| 1 | Message service, notifications, loopback calls (sections 2 and 3) | A on the same phone |
| 2 | Messaging over the relay (section 4) | A remote, B |
| 3 | In-app gateway setup (section 5) | Every user’s own gateway |
| Later | Survey form in the app, paste-in route | All, including C |

Left out: survey forms, paste-in, push delivery while the bridge is stopped, stored message history, and any Build Branch change.

## 2. Design

Messaging is a separate service beside the GitHub tools. Do not add values to `ToolOperation`: it would touch policy, approval, audit and relay code that messaging does not need.

### 2.1 Flow

1. The agent posts a message with its session bearer and receives an ID.
2. Gitana posts a notification.
3. The operator taps a choice or types a reply.
4. The agent polls the ID until the status changes.

### 2.2 Loopback API

| Call | Body or result |
| --- | --- |
| `POST /api/v1/messages` | `{"kind":"notice","text":"…","severity":"info"}` |
| `POST /api/v1/messages` | `{"kind":"decision","text":"…","choices":["Yes","No"]}` |
| `POST /api/v1/messages` | `{"kind":"question","text":"…"}` |
| Result of each POST | `{"id":"msg_…","status":"pending"}`, HTTP 202; a notice returns `delivered` |
| `GET /api/v1/messages/{id}` | `{"id":"…","status":"pending","answer":"…"}` |

### 2.3 Rules

`status` is one of `pending`, `answered`, `dismissed`, `expired` or `delivered`.

- `severity` is `info`, `warning` or `error`.
- `text` is 1 to 500 characters. A decision has 2 or 3 distinct choices of 1 to 20 characters. A reply is cut at 1,000 characters.
- Reject unknown fields and wrong types, as the tool routes do.
- A message expires after 10 minutes. A session may have 3 pending messages and send 6 per minute.
- Only the session that sent a message can read it. Another session gets `NOT_FOUND`.
- Messages live in memory. Session end removes them and cancels their notifications.
- If notifications are not permitted, return an error instead of accepting the message.
- An answer never approves a write. Write approval is unchanged.

### 2.4 Notifications

- Use a new channel, `gitana_agent_messages`, with high importance.
- Title: "Agent question", "Agent decision" or "Agent notice", followed by the principal ID, so it cannot pass as a Gitana prompt.
- Decision: one action button per choice. Question: one `RemoteInput` reply action. Notice: no action.
- The reply action needs `FLAG_MUTABLE` with an explicit intent. All other pending intents stay immutable.
- Each action carries the message ID and a random one-time token, and the receiver checks both.
- Set private lock-screen visibility, and require authentication for actions on Android 12 and later.
- Never log message or reply text.

## 3. Implementation steps

Paths are relative to `…/com/inscopexlabs/gitana/gitbridge/` inside each module.

| Step | Where | Change |
| --- | --- | --- |
| 3.1 | `bridge/core`, new package `core/messaging` | Models, `MessageService` (create, get, answer, dismiss, expire, end session), a `MessageNotifier` port. Inject clock and ID source |
| 3.2 | `bridge/local`, new `routes/MessageRoute.kt` | Parse with `StrictJson`; use the guard’s owner as the message owner |
| 3.3 | `bridge/local`, `LocalServer.kt` | Add both calls to `dispatchRoute`, behind the existing authentication, size, rate and concurrency guards |
| 3.4 | `app`, new `messaging/AndroidMessageNotifier.kt` | Follow `approval/AndroidApprovalNotifier.kt`; use a separate notification ID range |
| 3.5 | `app`, new `messaging/MessageReplyReceiver.kt` | Not exported; declare in `AndroidManifest.xml`; follow `ApprovalBroadcastReceiver.kt` |
| 3.6 | `app`, `di/BridgeGraph.kt` | Wire service, notifier and route; register a `SessionEndListener`; expire messages with the existing expiry tick |
| 3.7 | `app`, `AndroidManifest.xml` | Extend the special-use description: “…so the connected agent can send requests, questions and notices to the user” |
| 3.8 | `docs/` | A short API note with one `curl` example per kind, and how to read the answer |

An agent only uses the new calls if it is told about them. Add the three calls to the instructions the agent receives for a local session, wherever those are generated.

## 4. Messaging over the relay

The relay is GET-only and forwards commands to the phone. Reuse that path and keep all message logic in the phone’s `MessageService`.

| Command | Parameters, in order | Result |
| --- | --- | --- |
| `cmd=note` | `severity`, `text`, `seq` | Message ID, `delivered` |
| `cmd=ask` | `kind`, `text`, `choices` (optional, split by `\|`), `seq` | Message ID, `pending` |
| `cmd=reply` | `id`, `seq` | Status and answer |

- Add the three commands to `COMMAND_SPECS` in `relay/worker/src/form.ts`, with tests.
- Handle them in `RelayNavigationAdapter.kt`, following `docs/x31/relay-adapter-design.md` for sequence numbers, capability links and retries.
- Show the links in the reply panel, so an agent can follow them.
- Limit relay text to 300 characters; the whole URL may not exceed 900.
- Return at once. The relay waits only 30 seconds, so the agent polls with `reply`.
- A repeated link must not post a second notification.

Before building, check that the chosen agent can open a link it composed itself. Test with an existing navigation command on a live session. If it cannot, it can’t be the video agent.

## 5. In-app gateway setup

Add a **Gateways** section in Setup with one entry each for Tool Bridge and Messaging: status, install, update and remove. Both can run in one Worker per user, switched on separately.

### 5.1 User steps

1. Create a Cloudflare account.
2. Create an API token limited to that account, with Workers Scripts edit and Workers KV Storage edit.
3. Paste the token into Gitana and tap **Install**.

### 5.2 What the app does through the Cloudflare API

1. Verify the token and pick the account.
2. Read the account’s `workers.dev` subdomain, or help the user create one.
3. Find or create the KV namespaces for devices and capabilities.
4. Upload the Worker script with its bindings and Durable Object migration.
5. Enable the script on `workers.dev`.
6. Generate the device secret on the phone and write only its verifier to KV.
7. Save the relay settings, call `/gitana/health`, and connect.

### 5.3 Rules

- Bundle the built Worker in the app, produced by CI from `relay/worker`. Do not download code at run time.
- Build the user bundle without the push broker routes or `GRANT_REGISTRY`.
- Do not keep the Cloudflare token after setup. Ask again for an update or removal.
- Never log the token or the device secret.
- Running setup twice must be safe. Never overwrite a Worker that Gitana did not create without asking.
- Show which step failed and Cloudflare’s error.
- Replace the registration workflow for users; keep it for development only.

Cloudflare documents the [script upload](https://developers.cloudflare.com/workers/configuration/multipart-upload-metadata/) and the [`workers.dev` switch](https://developers.cloudflare.com/api/resources/workers/subresources/scripts/subresources/subdomain/methods/create). The full sequence has not been tried. Confirm the exact token permissions and migration fields on a fresh account first.

## 6. Tests, video and resubmission

### 6.1 Done when

- [ ] Unit tests cover validation, limits, expiry, owner isolation and session end.
- [ ] Route tests cover all three kinds, a missing bearer and an unknown ID, in `LocalServerRoutesTest.kt` style.
- [ ] Robolectric tests cover the notification actions, a wrong token and denied permission.
- [ ] The pull request’s **Build Debug APK** workflow is green.
- [ ] On a phone: each kind arrives while Gitana is in the background, and the agent reads the answer.

* [ ] Worker and adapter tests cover `note`, `ask`, `reply` and a repeated link.
* [ ] Installer tests use a fake Cloudflare API, including each failing step and a second run.
* [ ] A fresh Cloudflare account is set up from the phone alone, and a remote agent’s question arrives.

### 6.2 Video script

Use a remote agent that passed the check in section 4, on an installed gateway.

1. Show the installed gateway in Setup.
2. Tap **Start bridge** and show the ongoing notification.
3. Press Home and give the agent its session link.
4. The agent sends a decision; tap a choice on the notification.
5. The agent asks a question; type the reply. It then sends a completion notice.
6. Tap **Stop Bridge**.

Keep session links, tokens and secrets off screen.

### 6.3 Resubmission

1. Merge after review, then run the **Build Release APK** workflow. It sets a higher version code and produces the `.aab`.
2. Test that build on the phone, then upload it to Play.
3. Record the video with the same build.
4. Update the declaration text: “The user starts the bridge so that a connected AI agent can send requests, questions and notices while the user is in another app. The user can stop it at any time.”
5. In app access notes, say that messages come from an external agent the user connects.
6. Check that the privacy policy and Data safety answers still match, since agent text and your replies now pass through the app.

Also tell reviewers in the app access notes that the relay needs the user’s own Cloudflare account.

Play review can take longer than the build. None of this code exists or has been tested yet.
