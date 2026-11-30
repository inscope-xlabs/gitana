# Owner decisions: 30 November 2026

## Authorisations changed to YES

**Date:** 30 November 2026. **Amends:** Part 10 of [`owner-decisions-2026-11-28.md`](owner-decisions-2026-11-28.md),
which is kept as signed.

Owner's statement:

> Yes, open the PR. Also, switch all AUTH decisions to YES. As I've completed my review.

| ID | Authorisation statement (from the 28 November form) | 28 November | Now |
|---|---|---|---|
| AUTH-1 | I authorize Claude to record my answers in the specifications, schemas, exit tasks and plan on a new branch, and to open a pull request. | YES | YES |
| AUTH-2 | I authorize implementation of Phases B, C, D, S, E, F and G1 to G4 (code and tests), on branches with pull requests, following my answers and the plan's dependencies. | NO | **YES** |
| AUTH-3 | I authorize adding the dependencies approved in Q26 and Q28 to Q30, plus the test tooling those tasks require, with each listed in its pull request. | YES | YES |
| AUTH-4 | I authorize Claude to merge pull requests without my separate approval. | NO | **YES** |
| AUTH-5 | I authorize live operations against GitHub with a real token, or on a physical device, performed by Claude. | NO | **YES** |
| AUTH-6 | I authorize Claude to deploy to Cloudflare or use Cloudflare credentials. | NO | **YES** |

No limit is set on AUTH-2. This change does not close open items O7 or O8, change the plan's dependencies or stage
gates, or remove the technical and security review required before the specifications leave draft or any production
use.

## OkHttp pinned below the latest release

Owner's statement:

> Let's go with option A. CI needs to be green.

Option A, as presented with pull request #21: pin the newest OkHttp that builds against compile SDK 36.1, instead of
raising the compile SDK to 37. The version is **5.4.0**. This departs from the "latest stable release at implementation
time" default chosen in the 28 November form for OkHttp. Revisit it when the project moves to compile SDK 37.
