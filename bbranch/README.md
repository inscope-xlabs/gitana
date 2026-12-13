# Build Branch (bbranch)

> New work follows the [unified pilot](docs/pilot/README.md). The plans this module was first built from are
> [closed](docs/pilot/plan-closure.md); references to them below are history.

Build Branch is a **module of the Gitana application**, not an application of its own. It
contains no Activity, no Application class, no launcher entry and no dependency on any other
Gitana module. The host application decides when the Build Branch screen is shown.

The module implements the Build Branch proof of concept of
`docs/build-branch/build-branch-minimum-end-to-end-poc-plan.md` against the architecture and
the functional requirements of
`docs/build-branch/build-branch-system-architecture-functional-specification-v3.md`.

## Layout

| Path | Purpose |
|---|---|
| `model/` | Domain models, the sealed UI state and the error model. No Android, no provider types. |
| `github/` | The provider port, the GitHub client and the in-memory stand-in. |
| `task/` | Task identity, repository paths and the agent handoff prompt. |
| `storage/` | The local artifact archive and the durable task record. |
| `workflow/` | The application workflow and the restart reconciliation. |
| `ui/` | The Compose screen, its ViewModel and the clipboard port. |
| `di/` | The composition root. |
| `docs/` | The integration guides for the host application and the POC runbook. |

## Integration

Everything outside this module root belongs to the host application. The exact edits that
are needed are written down in `docs/integration/`, one document per delivery stage.

## Coding standards

Every file in this module is classified against `docs/Coding Standards.md` and its target
stage is named in its KDoc. The stages are closed in the order of the delivery plan:

1. Module scaffold, no behaviour.
2. Minimum footprint at Standard 1 (stages 1 to 3), with the operator interface first.
3. The core files at Standard 2 (stages 4 and 5), with the test suite.
4. The remaining secondary files at Standard 1.
