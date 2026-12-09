# Relay deployment runbook

Applies owner decisions Q27 and O7: manual dispatch only, a protected environment, a dedicated Cloudflare account.
AUTH-6 (30 November 2026) authorises deployment. No secret is written in this file.

## What exists

| Item | Value |
|---|---|
| Workflow | [`.github/workflows/relay-deploy.yml`](../../.github/workflows/relay-deploy.yml), `workflow_dispatch` only |
| Worker name | `gitana-relay` |
| Hostname | `gitana-relay.gitana.workers.dev` (the account's `workers.dev` subdomain is `gitana`) |
| GitHub secrets | `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID` |
| GitHub environment | `relay-production`, with the owner as required reviewer (the owner confirms this in Settings, Environments) |
| KV namespaces | `gitana-device-registry`, `gitana-capability-registry`, `gitana-grant-registry` |
| Durable Object | `DeviceSession`, SQLite-backed (`new_sqlite_classes`) |

## How a deployment runs

1. Actions, Relay Worker Deploy, Run workflow on `main`, and type `deploy`.
2. The reviewer approves the run in the `relay-production` environment.
3. The job installs, type checks and runs every Worker test and the deploy-script tests. The token is not present for
   these steps.
4. `scripts/resolve-kv.mjs` looks each KV namespace up **by title** and writes its ID into the job's own copy of
   `wrangler.toml`. It creates `gitana-grant-registry` if it is missing and nothing else: a missing device or capability
   registry stops the run. Nothing is committed back.
5. `wrangler deploy` publishes the Worker.
6. The job requests `https://gitana-relay.gitana.workers.dev/gitana/health` and requires `{"status":"ok"}`.

A run that is not on `main`, or where the word is not `deploy`, is skipped before it asks for approval.

## What a deployment does not do

- It does not set a GitHub token. The broker routes (`/gitana/broker/v1/*`) answer 503 until a `GITHUB_TOKEN` Worker
  secret exists, and the relay specification says the relay holds no GitHub credential, so that is the owner's decision
  and a manual `wrangler secret put GITHUB_TOKEN`.
- It does not register a device or a credential. The phone's device ID, credential verifier and registry entry are a
  separate step, and a credential never travels by chat, URL or command line (relay specification 11.3).
- It does not close IR-008. That needs a byte-identical retry shown through the deployed relay from a registered device.

## If a step fails

| Failure | Cause and fix |
|---|---|
| `no namespace titled "..." exists` | The KV namespace has a different title. Rename it in the dashboard (Storage and Databases, KV) to the title in the table above. |
| `HTTP 403` from the Cloudflare API | The token lacks Workers KV Storage: Edit or Workers Scripts: Edit, or is limited to another account. |
| Health check fails after a successful deploy | The account has no `workers.dev` subdomain yet, or the subdomain is not `gitana`. Check Workers and Pages in the dashboard, and correct `RELAY_HOST` in the workflow. |
| Migration error about key-value namespaces | Should not occur: `wrangler.toml` uses `new_sqlite_classes`. |

## Token scope

The token created on 8 December 2026 also carries Workers R2 Storage, Cloudflare Pages, Containers, Workers Builds and
Workers Agents permissions, plus user details and memberships. The relay needs only Workers Scripts: Edit, Workers KV
Storage: Edit and Account Settings: Read (the relay specification asks for least-privilege tokens). Narrow the token
after the first successful run, or roll it with only those permissions, and update the GitHub secret.
