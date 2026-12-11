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

## Register a phone device (Track A / IR-008)

The phone generates and holds the relay-device credential. Only the non-secret
verifier (`base64url(SHA-256(UTF-8 of the credential))`) is ever typed or
pasted into GitHub Actions. The credential itself never leaves the phone
(relay specification 11.3).

### Owner steps

1. On the phone, open the app → Setup / Credentials.
2. Ensure a Device ID is set (format `dev_<opaque>`, matching
   `^dev_[A-Za-z0-9_-]{1,128}$`).
3. Provision the relay device credential:
   - Either tap **Generate** (the one-time secret is shown once; you do not need
     to copy it for registration), or enter a 43-character base64url secret and
     store it.
4. Tap **Show relay verifier**. The screen displays a 43-character base64url
   string. Copy it. This is the verifier only; it is not the credential.
5. In GitHub: Actions → **Relay Register Device** → Run workflow on `main`.
   - action: `register`
   - device_id: the Device ID from the app
   - verifier: the copied verifier
   - confirm: type `register-device`
   - leave `replace` empty unless you are deliberately overwriting a different
     device mapping for the same verifier
6. Approve the `relay-production` environment when prompted.
7. The job log must end with `SUCCESS: device registry holds the verifier for
   the requested device id.` No secret appears in the log.
8. On the phone, enable the relay, set the connect URL to
   `wss://gitana-relay.gitana.workers.dev/gitana/device/connect` (or the current
   production host), keep the same Device ID, and connect. The device should
   appear online.

### Revoke

Run the same workflow with action `revoke` and the same device_id + verifier.
The key is deleted from `gitana-device-registry`.

### What cannot be verified without the phone

- That the verifier shown by the app matches the credential the phone will
  present on the WebSocket upgrade.
- That the device actually becomes online after registration (requires the
  physical device and a successful WebSocket handshake).
- End-to-end IR-008 byte-identical retry through the registered device.
