# Relay navigation adapter: design note

**Status: implemented to Standard 1 on 5 December 2026; not accepted, and not run on a device or a deployed relay.** This note covers the "navigation adapter" in the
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
       -> CapabilityRegistry, SessionService, DraftCommandService (E7), NavigationPanelBuilder (E6)
       -> SessionAccessGate -> BridgeService (the same pipeline, policy and approval as the local path)
```

`bridge/core` cannot see relay types, so the adapter has its own small delivery and answer types, and one port,
`CapabilityRoutePort`, to tell the relay about a new link. `BridgeGraph` builds both parts and is the one consumer of the
relay's events. The operator chooses the relay when entering a task; the app refuses to plan a relay session while the
relay is not connected, so that no task branch is created for a session that cannot start.

## 3. Rules the adapter applies

1. **The phone's record is authoritative.** A command is accepted only for a link the phone issued. The relay's
   `session_id` names the WebSocket connection, not a Gitana session; the session comes from the link.
2. **The first link.** Session creation registers a link with the relay before the capability registry knows it. On its
   first delivery the adapter checks it against the session's stored credential hash and takes it into the registry.
3. **A link is used up exactly when a command advances `seq`.** A bare open, `status`, `show` and `preview` answer on the
   same link and update what that link permits to match the panel. A refused command consumes nothing.
4. **The new link is registered with the relay before it is returned.** If the relay cannot be told of it, the current
   link is kept.
5. **One delivery at a time.** Deliveries are handled one after another, so a second copy of a link finds it consumed
   and gets the cached reply; nothing runs twice. **Choice:** a single lock instead of the E9 claim calls.
6. **Reuse suspends the session** (E8). The operator sees the suspended session and can resume it.
7. **Principal.** **Choice:** `relay-session:<session id>`, derived from the phone's own session record. The agent and
   relay supply nothing (E5).
8. **One parser.** Commands go through `DraftCommandService.handleUrl`, which percent-decodes each value once. A
   parameter that would smuggle a second parameter into that query is refused.
9. **Commit** builds a normal request and submits it. A change replies at once while approval is pending; the result is
   shown by a later `status`. A read waits up to 20 seconds. Request lifetime is at most 300 seconds.
10. **Agent-written content follows the existing E9 gate.** The adapter has no switch of its own. Without a recorded
    channel qualification for the session, writing a file and opening a pull request are refused; reads and branch
    listing work.
11. **Repository content is marked as data.** Every line of it is prefixed, control and direction characters are
    replaced, and it is cut off with a notice when the panel's 8192 bytes run out.
12. **Scope and data follow the E6 panel.** **Choice:** the adapter appends them, and the panel builder is unchanged.

## 4. Operations

`list_branches`, `read_file`, `write_file` and `create_pull_request`, each only if the session grants it. The grant
rules already refuse `create_branch` and `delete_file` to agents.

| Operation | Draft fields (**Choice** for defaults) |
|---|---|
| `list_branches` | none |
| `read_file` | `path`, optional `ref` (the task branch) |
| `write_file` | `path`, `content`, optional `branch` (the task branch) and `message` |
| `create_pull_request` | `title`, `head`, optional `base` (the plan's base branch), `body` |

The repository comes from the session grant, and the grant rules check every path and branch. `expected_file_sha` is
refused, because the relay path cannot yet enforce it.

## 5. Not covered

These are recorded in the [Issues Register](issues-register.md) (IR-008 to IR-012).

- **An identical retry could not reach the phone (IR-008).** The Worker used to remove the previous link as soon as the
  phone registered a new one. Since 7 December 2026 it keeps the replaced link for 90 seconds, capped at its own expiry,
  and forwards a request on it to the phone, which decides between retry and reuse. The fix is merged and its tests pass
  in CI; it has not run on a deployed relay, so IR-008 stays open until it has.
- **Writes are blocked in the app as built.** No screen records a channel qualification (IR-009).
- `preview` is not given the branch's current head and file, so "a moved head fails the write" (E7) is not enforced
  beyond GitHub's own checks (IR-010).
- Long file content is cut off with no paging; a link lives 10 minutes and `status` does not renew it; ending a session
  does not tell the relay to drop the link; reuse raises no notification of its own (IR-011).
- Nothing here has run against a deployed relay or a real device (G1, G2), and E9 channel probing is not started.
