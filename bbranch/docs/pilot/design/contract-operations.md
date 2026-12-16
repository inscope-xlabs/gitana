# Contract operations (ADD-011, PLN-4)

**Status:** Partial. Written during P2.7; PLN-4 is **not yet met** (see the last section).  
**Rule:** each operation lists its pre-conditions, post-conditions and failure modes. Every statement was checked
against the code on `main` after #117 and #118; the test that covers it is named.

## 1. Freeze a guided-setup task (`TaskSetupViewModel.publish`)

| | |
|---|---|
| Pre-conditions | The task is not already frozen on a version older than 1.3. The contract has no `ContractValidator` issue, which includes at least one success criterion. A token is held and GitHub resolves it to an operator. The base commit is a valid SHA, or GitHub returns the head of the repository. |
| Steps | Verify the operator, resolve `base_sha`, write the document with `Btc13Mapper`, validate it as `BuildBranchContract`, store the canonical bytes and their SHA-256 together. |
| Post-conditions | `PublishedContract.contractJson` holds the BTC 1.3 bytes with `contract.profile = single_branch` and `created_by = github:<id>:<login>`. `digest` is the SHA-256 of those bytes. Rebuilding the contract in memory returns the stored bytes and digest (CON-7). |
| Failure modes | `LEGACY_READ_ONLY`: the task was frozen on 1.1. `CONTRACT_INVALID`: a rule or the schema refuses the contract. `OPERATOR_NOT_VERIFIED`: GitHub did not confirm the operator; nothing is stored and nothing is invented. `BASE_NOT_RESOLVED`: the head commit cannot be read. `CONTRACT_NOT_PUBLISHED`: `Btc13Mapper` refused (blank or malformed subject). |
| Tests | `TaskSetupViewModelTest` (published as 1.3 with a stable digest; not frozen without an operator; legacy opens read-only), `Btc13MapperTest`, `ContractValidatorTest` (success criterion). |

## 2. Freeze a dossier task (`FreezeGate`, gate F1)

| | |
|---|---|
| Pre-conditions | The token verifies to an operator and the contract's `created_by` is that operator's subject (`V31Workflow.freeze`, PIR-025). The contract is on the current version (`V31.CONTRACT_VERSION`, 1.3) and passes the 1.3 schema, `contract.profile = dossier` and the cross-field rules of `Btc12Validator`. |
| Post-conditions | The baseline record names `contract_schema_version = 1.3`. |
| Failure modes | Refused before the gates: no verifier configured, token not verified, `created_by` differs from the verified operator. `LEGACY_CONTRACT_VERSION`: the contract is on 1.2. `SCHEMA_VIOLATION` with field `contract.profile`: the profile is not `dossier`. Every other `Btc12IssueCode` as before. No baseline is written on any failure. |
| Tests | `V31WorkflowServiceTest` (creator mismatch refused; unverifiable token refused), `FreezeGateTest` (1.2 validates but cannot be frozen; `single_branch` refused; wrong version refused), `JsonSchemaTest`. |

## 3. Read a task frozen before 1.3

| | |
|---|---|
| Guided setup (1.1) | The stored bytes and digest are kept as they are. The task opens and shows its state; `publish` refuses with `LEGACY_READ_ONLY`. |
| Dossier (1.2) | `Btc12Contract.parse` and `Btc12Validator.validate` still read and check it against the 1.2 schema, so an in-flight task is not stranded. `FreezeGate` refuses to freeze it again. |
| Not done | Continuing a legacy task through an operator-confirmed new 1.3 revision (CON-5) is not built. Until then the way forward is a new task. |

## 4. Still to document before PLN-4 can close

Provisioning the contract onto the branch, collecting and checking a delivery against the contract digest, the dossier
response and transfer gates, and the migration of legacy contracts (P2.6). Their behaviour is in the code but has not
been written up here.

## 5. Deviation from design §7, step 4

`BuildTaskContract` and `Btc12Contract` are still in use. `BuildTaskContract` remains the in-memory model of the
original flow and carries the frozen 1.3 bytes in `frozenJson`; `Btc12Contract` is the document reader of the dossier
flow and now reads 1.3. They have not become legacy-only readers. Removing them means moving about 57 call sites to
`BuildBranchContract` and is not part of this package. The owner should decide whether that is P2.7 or later work.
