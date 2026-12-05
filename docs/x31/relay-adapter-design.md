# Relay navigation adapter: design note

**Status: implemented to Standard 1 on 5 December 2026; not accepted.** This note covers the "navigation adapter" in the
Phase E diagram of [`merged-plan.md`](merged-plan.md): the part that carries a `nav_command` from the relay to the
phone's bridge and carries the `nav_reply` back. It replaces the scaffold first opened in pull request #57. It is not an
owner decision. The choices marked **Choice** below were made to build it and can be changed.

## 1. What it is built from

| Source | What it settles |
|---|---|
| `merged-plan.md` E6, E7, E8, E9 | Panels, commands and drafts, rolling single-use links, one forward per delivery |
| `relay-envelope.v1.json` and `proposals-o5-o6.md` | Frame shape and payload fields |
| `relay/worker/src` | What the relay actually sends and accepts |

`merged-plan.md` records O5 and O6 as approved on 29 November 2026. The header of `proposals-o5-o6.md` still says
"draft, not approved", and `owner-decisions-2026-11-29.md` says the O5 fields are to be drafted for approval. The code
on both sides already follows the proposal. **The owner should confirm O5 and O6, or correct the plan.**

## 2. Parts

```
RelayConnectionManager.events()
  -> RelayNavigationPump (bridge/relay)   reads the envelope, builds the nav_reply, sends it
  -> RelayNavigationAdapter (bridge/core) decides what the command means
       -> CapabilityRegistry, SessionService, DraftCommandService, NavigationPanelBuilder
       -> SessionAccessGate -> BridgeService (the same pipeline, policy and approval as the local path)
```

`bridge/core` cannot see relay types, so the adapter has its own small delivery and answer types, and one port,
`CapabilityRoutePort`, to tell the relay about a new link.

## 3. Rules the adapter applies

1. **The phone's record is authoritative.** A command is accepted only for a link the phone issued. The relay's
   `session_id` names the WebSocket connection, not a Gitana session; the session comes from the link.
2. **The first link.** Session creation registers a link with the relay before the capability registry knows it. On its
   first delivery the adapter checks it against the session's stored credential hash and takes it into the registry.
3. **Reads consume nothing.** A bare open or `status` shows the current panel on the same link, and updates what that
   link permits to match the panel. `show` also consumes nothing.
4. **An accepted change of state rolls the link.** The new link is registered with the relay, then returned. A refused
   command consumes nothing and does not advance `seq`. If the relay cannot be told of a new link, the current link is
   kept.
5. **One delivery at a time.** Deliveries are handled one after another, so a second copy of the same link finds it
   consumed and gets the cached reply; nothing runs twice. **Choice:** a single lock instead of the E9 claim calls.
6. **Reuse suspends the session** (E8). The operator sees the suspended session and can resume it.
7. **Principal.** **Choice:** `relay-session:<session id>`, derived from the phone's own session record. The agent and
   relay supply nothing (E5).
8. **Percent-decoding happens once**, here. `+` stays `+`. Invalid sequences and invalid UTF-8 are refused.
9. **Commit** builds a normal request and submits it. A change replies at once while approval is pending; the result is
   shown by a later `status`. A read waits up to 20 seconds. Request lifetime is at most 300 seconds.
10. **Agent-written content is off** until the operator turns it on for the session (E7). Channel qualification (E9) is
    not built, so the operator's switch is the only control. **Choice.**
11. **Repository content is marked as data.** Every line of it is prefixed, control and direction characters are
    replaced, and it is cut off with a notice when the panel's 8192 bytes run out.

## 4. Operations

`list_branches`, `read_file`, `write_file` and `create_pull_request`, each only if the session grants it. The grant
rules already refuse `create_branch` and `delete_file` to agents.

| Operation | Draft fields (**Choice** for defaults) |
|---|---|
| `list_branches` | none |
| `read_file` | `path` |
| `write_file` | `path`, `content`, optional `message` |
| `create_pull_request` | `title`, `head`, optional `base` (the plan's base branch), `body` |

Repository, task branch and read ref come from the session grant.

## 5. Not covered

These are recorded in the [Issues Register](issues-register.md) or remain acceptance work.

- **An identical retry cannot reach the phone.** When the phone registers a new link, the Worker removes the previous
  one, so the relay refuses the 90 second byte-identical retry of E8 before the phone sees it. A viable fix is for the
  Worker to keep the previous hash for 90 seconds.
- `preview` records the session's task commit, not the branch's current head and file, so "a moved head fails the write"
  (E7) is not enforced beyond GitHub's own checks.
- Long file content is cut off; there is no paging.
- A link lives 10 minutes. Reading with `status` does not renew it.
- Ending a session does not tell the relay to drop the link; the phone refuses it.
- Reuse suspends the session but raises no notification of its own.
- Nothing here has run against a deployed relay or a real device (G1, G2), and E9 channel probing is not started.
