# RIR-006 probe test

Real-token test of the candidate write probes in
[credential model §4.2](../docs/rorg-credential-and-authorization-model-v1.md) (RIR-006).

**Do not run this from `gitana`.** It is public, so run logs and reports would be public.
The workflow here is a template and is deliberately not under `.github/workflows/`.

## Setup

1. Create two throwaway **private** repositories, each with a README. Enable Issues on the first.
2. Read-only fine-grained PAT: first repository only, Contents: read.
3. Write PAT: both repositories, write access to Contents, Pull requests, Issues,
   Administration, Webhooks and Variables.
4. In the first repository, add `rorg_probe_test.py` at the root and
   `rir006-probes.yml` as `.github/workflows/rir006-probes.yml`, on the default branch.
5. Add Actions secrets `RORG_RO_PAT` and `RORG_RW_PAT`.
6. Run **Actions → RIR-006 probe test**. The report is in the run summary.
7. Delete the secrets and revoke both PATs.

## Verdicts

| Verdict | Meaning |
|---|---|
| `USABLE` | Read token refused (403), write token got a validation error (422) |
| `CANNOT_TELL_APART` | Both refused |
| `UNSAFE` | A write request succeeded; inspect the repository |
| `INCONCLUSIVE` | Anything else |

Scope check: `read_only_http` should be 404 and `control_http` 200.

## Limits

Only the six listed permissions are probed, and one unreachable second repository does not
prove the token reaches no others. A clean run does not close RIR-006: the owner still has to
accept these limits.
