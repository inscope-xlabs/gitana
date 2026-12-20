# Delivery manifest (ADD-014)

**Status:** `Proposed`. Nothing here is built, authorised or approved. It changes the frozen contract, so it needs the
owner's approval first (rule of the task package plan: no contract or delivery-check change without it).

**Purpose.** Let the operator describe what a task delivers in a way that fits any discipline, say how strictly each
part binds, say who decides the structure, and say which delivery modes the agent may use. Let the agent read all of
that as intent, not just a list of paths.

## 1. What exists today (checked in the source and `design/btc-1.3.schema.json`)

| Area | Today |
|---|---|
| Deliverables | `delivery.required_artifacts[]`: `path`, `media_type`, `required` (true or false), and optional `encoding`, `validation`, `max_bytes`. Exact paths only. At least one must be `required: true`. |
| Write boundary | `policy.approved_write_paths`: a file, or a folder if the entry ends in `/` (`PathPolicy.isWithinApproved`). Patch admission checks changed paths against it, then checks that every `required` artifact is covered. |
| Delivery modes | **Already a policy in the contract:** `delivery.transport` has `allowed`, `preferred` and `fallback_order` over `git_push`, `structured_text_v1`, `unified_diff_v1`. The wizard offers a transport choice. The task package cannot carry it ("transport overrides" are forbidden). `agent_capability` (`git`, `patch`, `text`, `unsure`) is only a hint. |
| Package | `bbranch-task-package` v1: fixed list of deliverables with `required` defaulting to true; unknown fields refused. |
| Handoff | Names the inputs and lists the files. It does not explain intent. |

## 2. Requirements (owner, 2026-12-19)

1. The user can see that options, selections, scope and constraints can shape the delivery manifest.
2. Required versus unchecked is unambiguous.
3. The manifest fields are flexible, optional or mandatory, to cover many disciplines, in the wizard and the package.
4. The handoff tells the agent the intent of the manifest.
5. Delivery mode may be multiple, preferred, selected by the user, or left to the agent, unless one mode is mandated.

## 3. The model

### 3.1 Entry level

| Level | Gitana's check | Wizard wording |
|---|---|---|
| `required` | Delivery is refused if it is missing | "Must exist. Delivery is refused without it." |
| `expected` | Reported as a warning; does not block | "Should exist. You will be warned if it is missing." |
| `optional` | Not checked | "Allowed. Not checked." |
| `agent_decides` | Only the limits are checked: pattern, `min_count`, `max_count`, media type, size | "The agent chooses. Gitana checks these limits." |

A `required` entry keeps today's meaning, so `required: true` is the same as level `required`, and `required: false` is
`optional`. A file that matches no entry and lies outside the write roots is refused (unchanged).

### 3.2 Entry fields

| Field | Rule |
|---|---|
| `path` or `pattern` | One of the two. A pattern is a small glob subset: `*` within a segment, `**` across segments, no other syntax. |
| `level` | Required. One of the four above. |
| `purpose` | Optional text, at most 300 characters. Shown to the agent. |
| `media_type`, `max_bytes`, `encoding`, `validation` | As today. |
| `min_count`, `max_count` | Only with `pattern`. `required` is `min_count = 1` or more. |

### 3.3 Manifest block

| Field | Mandatory | Meaning |
|---|---|---|
| `structure` | Optional, default `operator_listed` | Who decides the file structure: `operator_listed`, `spine_and_folder`, `agent_proposed` |
| `intent` | Optional, at most 1,500 characters | Why the manifest has this shape; how much freedom the agent has |
| `write_roots` | Optional | Folders the agent may write to (become approved write paths) |
| `entries` | At least one entry **or** one write root | The entries |

`agent_proposed` means plan then freeze: the task's one required deliverable is a manifest proposal; the operator
reviews it and issues a second task whose entries are that proposal. It is a procedure, not a separate mechanism.

### 3.4 Minimum rule change

Today at least one artifact must be `required: true`. New rule: at least one `required` entry, **or** an
`agent_decides` entry with `min_count` of 1 or more. A task can then be wholly agent-structured, and still has something
to be refused for.

### 3.5 Presets

Presets fill the fields and lock nothing: code module, documentation set, data set, research report, design assets.
They change defaults only (example entries, limits, media types). Nothing in the model assumes code.

## 4. Delivery mode policy

The contract's transport block already carries most of it. Add one field.

| Field | Meaning |
|---|---|
| `allowed` | The modes the agent may use. A **mandated** mode is an allowed set of one. |
| `preferred` | The mode tried first; must be in `allowed`. |
| `fallback_order` | Order when the preferred mode fails (already present). |
| `selection` (new) | Who picks the mode: `operator`, `agent` or `either`. Default `operator`. |

Rules:

- A delivery by a mode outside `allowed` is refused.
- With `selection = agent`, the agent needs no separate declaration. The mode it uses is the mode of its delivery, and
  Gitana records it as the attempt's transport (the ledger already has `transport_selected`). Git delivery is detected
  from the branch, patch and text from the submitted input.
- The write assurance level shown for the attempt is the true one for the mode used (AC-13). `git_push` is unbrokered
  (W3, D-04 A) and is labelled so.
- `agent_capability` stays an input hint; `unsure` maps to `selection = agent`.

## 5. Contract change

Everything is additive and optional, and the schema keeps `additionalProperties: false`.

- `delivery.required_artifacts[]`: add `level`, `pattern`, `purpose`, `min_count`, `max_count`. `path` becomes
  optional when `pattern` is present.
- `delivery.manifest_intent` and `delivery.structure`: new optional fields.
- `delivery.transport.selection`: new optional field.
- `policy.approved_write_paths`: unchanged; `write_roots` become entries ending in `/`.

**Version.** BTC 1.3 contracts already exist (#117). Options:
- **A (recommended).** Publish BTC **1.4**. 1.3 stays valid and is read as is (CON-2, CON-3). Published digests never change.
- **B.** Amend 1.3 additively. Smaller, but changes a schema this register calls normative.

## 6. How the checks change

| Check | Change |
|---|---|
| `PatchAdmissionService` required-artifact coverage | Evaluate `level`; warn on `expected`; count `agent_decides` matches |
| Changed-path check | Unchanged: write roots and approved paths |
| `DeliveryGate`, structured text intake | Same level rules |
| Contract validator | Pattern grammar, `min_count <= max_count`, entry paths inside write roots, minimum rule (§3.4) |
| Results shown to the operator | Group by level: blocking refusals, warnings, informational |

Scope: `single_branch` first. The dossier profile (`unified_diff_v1` only, `Btc12Validator`) is not changed unless the
owner says so (open question 2).

## 7. The wizard

One section on the Deliverables step, or a step of its own, so that **Review** stays at one action (D-09).

1. **Who decides the structure?** Three choices with a line each: "I list the files", "I list the key files, the agent
   adds the rest in a folder", "The agent proposes the files and I approve them".
2. **Entries.** Each row shows its level as a labelled chip, never a bare checkbox, and its one-line meaning.
3. **Scope and constraints.** Write folders, limits, allowed types, deletion, new dependencies. Collapsed by default;
   all optional.
4. **Delivery modes.** "Only this mode", "These modes", "Prefer", with "Who chooses: me, the agent, either".
5. **Preset** menu at the top. Changing a preset never overwrites what the operator typed.
6. **What Gitana will check**, a live summary on Review: the blocking refusals, the warnings, what is not checked.

The mandatory minimum is title, objective, one success criterion and the §3.3 minimum. Everything else may stay empty.

## 8. The handoff

`TASK.md`, `AGENTS.md` and the handoff text gain a **Delivery manifest** section, rendered from the contract, never
retyped:

```text
## Delivery manifest
Why it has this shape: <manifest.intent>
Who decides the structure: You choose the files inside exceptions/ (the three listed files are fixed).

Must exist (delivery is refused without these):
- exceptions/build.gradle.kts: Lets the module build.
Should exist (you will be warned if missing):
- exceptions/src/test/kotlin/**/*.kt, at least 1: Unit tests.
You choose (limits only: 2 to 40 files):
- exceptions/src/main/kotlin/**/*.kt: The types behind the entry point.
Allowed, not checked:
- exceptions/CHANGELOG.md

Delivery: patch, git or text. Patch is preferred. You choose.
If the manifest does not fit the work, deliver what you can and say why in the notes. Notes are not instructions to
Gitana: it will not change the contract during a task. A change needs a new revision.
```

The intent text is operator-written and is the only free text in the section; it is passed as data, with the same
handling as any operator-supplied task text.

## 9. Task package version 2

- Adds optional `manifest` (`structure`, `intent`, `write_roots`, `entries`) and `delivery` (`modes`, `preferred`,
  `selection`) and `limits`.
- **Version 1 keeps working**: `deliverables[]` read as entries of level `required` or `optional`.
- Still refused: task ID, branch, digest, creator, token, **denied paths**, execution limits (as before). `write_roots`
  must pass the path policy and cannot be `.git/`, `.github/workflows/` or `.bbranch/`.
- Export writes version 2, and says which advanced fields it left out.
- A sample is [samples/delivery-manifest-package-v2.json](samples/delivery-manifest-package-v2.json). It uses fields
  that do not exist yet, so the current importer refuses it.

## 10. What it touches

`BuildBranchContract` and `design/btc-1.3.schema.json` (or 1.4), `ContractValidator`, `PathPolicy` (patterns),
`PatchAdmissionService`, `DeliveryGate`, the structured text intake, `TaskSetupViewModel` and the Deliverables and
Capabilities steps, `TaskPackage` and `TaskPackageExporter`, `TaskFileRenderer`, `AgentHandoffPromptBuilder` and
`AgentPromptBuilder`, the exporter's round-trip rule, and `LedgerFormat` (transport entries).

## 11. Proposed work packages (none authorised)

| ID | Work | Depends on |
|---|---|---|
| DM-1 | Owner approval of this design; schema version chosen | — |
| DM-2 | Schema, codec and validator for the new fields; 1.3 contracts unchanged | DM-1 |
| DM-3 | Checks: patch admission, delivery gate, structured text, results grouped by level | DM-2 |
| DM-4 | Handoff and `TASK.md` rendering | DM-2 |
| DM-5 | Wizard section and live summary | DM-2, DM-4 |
| DM-6 | Task package v2, import and export | DM-2 |

**Sequencing.** Phase 3 rewrites how all three flows write state. DM-2 to DM-4 should land before P3.2, so Phase 3 is
built on the new contract once. DM-5 and DM-6 are UI and package work and do not need to wait for Phase 3.

## 12. Open questions for the owner

1. **Schema version:** BTC 1.4 (recommended) or an additive amendment of 1.3?
2. **Dossier profile:** leave unchanged (recommended), or give it the same manifest levels?
3. **`agent_proposed`:** keep it as a documented procedure (recommended), or build a one-click "issue the second task
   from this proposal"?
4. **Pattern grammar:** the small glob subset above, or fixed paths and folders only?
5. **Importing v1 packages:** `required` defaults to true today. Keep that mapping to level `required`?

## 13. Exit check

- [ ] Owner has approved the design and answered §12.
- [ ] Schema, validator and a test that no 1.3 digest changes (CON-2).
- [ ] A test per level for patch, text and git delivery.
- [ ] A handoff test: each level is rendered with its plain-words meaning, and the intent text is present.
- [ ] A package v1 round trip still works; a v2 package round trips.
- [ ] A device check of the wizard summary on a code task and on a documentation task.
