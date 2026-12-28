# Gitana Agent Classes and Routes

Version 0.1 (draft) · 2026-12-25

## 1. Two separate ideas

- **Class** = what the agent can do. It is a property of the agent.
- **Route** = how a request and its result travel. It is a property of the connection.

A class never names a route. "Loopback" is a route. "Text" is a class.

## 2. Classes

| Class | Short name | The agent can | The agent cannot be assumed to |
|---|---|---|---|
| A | Shell | Run shell, Git and curl | Run on the same device as Gitana |
| B | HTTPS GET | Open HTTPS GET links | Send headers, POST, or run commands |
| C | Text | Return a diff patch or text output; read what is pasted or attached to it | Make any network request |

The class is decided by what the agent can actually do during the task, not by its product name.

## 3. Routes by module

| Module | Class A | Class B | Class C |
|---|---|---|---|
| Tool Bridge | `TB-LOOPBACK`: curl to the phone's local endpoint | `TB-RELAY-GET`: GET links through the relay | `TB-PASTE`: pasted operation request, copied result |
| Build Branch | `BB-SUBMISSION-REPO`: push to an isolated submissions repository | `BB-RELAY-GET`: content assembled through the relay | `BB-PASTE`: structured text or unified diff |
| RORG (proposed) | `RORG-DIRECT`: HTTPS request with the grant in a header | `RORG-LINK`: short-lived read-only GET links | `RORG-PASTE`: content pasted or attached by Gitana |

Tool Bridge and Build Branch names come from section 5 of the Build Branch remediation programme (`bbranch/docs/pilot/extended/`). RORG names are new and not yet approved.

## 4. Route rules

1. `TB-LOOPBACK` works only if the agent can reach `127.0.0.1` on the phone. A cloud-hosted Class A agent cannot.
2. `BB-SUBMISSION-REPO` does not use loopback.
3. Each module has one execution core. Routes translate requests and do not call GitHub themselves.
4. No agent receives a GitHub credential for the real target repository.
5. Every RORG route enforces the same grant limits. For `RORG-PASTE`, Gitana enforces them before releasing content.
6. A grant is not bound to an agent identity. Holding it is enough, so it must be narrow, short-lived and revocable.

## 5. Open points

| # | Question | Answer |
|---|---|---|
| 1 | May a more capable agent use a simpler route (A using a B or C route)? | Yes, with the same limits (owner, 2026-12-25) |
| 2 | Which route serves a cloud Class A agent for Tool Bridge? | `TB-RELAY-GET` until a header-based relay route exists (owner, 2026-12-25) |
| 3 | Is a platform "connector" a fourth route? | Treat it as a route, not a class; define it when one is chosen (owner, 2026-12-25) |
| 4 | May a Class B link be handed over in ordinary chat? | Yes, narrowly: read-only, revocable, one commit and approved paths, 15 minutes maximum, revoked when the task ends ([D-RORG-12](../modules/rorg/docs/decision-register.md), 2026-12-25) |

This file defines terms and intended routes. It does not say which routes are built or tested.
