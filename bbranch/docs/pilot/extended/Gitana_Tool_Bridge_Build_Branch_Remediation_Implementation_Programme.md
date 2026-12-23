# Gitana Tool Bridge & Build Branch

## Remediation Review and Authoritative Implementation Programme

**Date:** 23 December 2026\
**Status:** Proposed implementation programme --- owner decisions
required before coding\
**Authoritative inputs:** 1.
`Gitana Bridge and Build Branch correction note.md`, 23 December 2026.
2. `Gitana_Class_A_engineering_note.md`, Revision 2, 23 December 2026.

------------------------------------------------------------------------

# Part I --- Review and implementation direction

## 1. Executive assessment

The remediation direction is sound and should supersede conflicting
parts of the existing design once the owner approves the decision gates
in Phase 0.

The governing architecture is:

-   Tool Bridge and Build Branch each have exactly one authoritative
    execution core.
-   Route adapters translate transport-specific input into the module's
    canonical request contract. They do not call GitHub.
-   The module core performs validation, policy enforcement, approval
    enforcement, repository operations, read-back verification and
    audit.
-   The operator remains the authority for acceptance and merge.
-   No agent or route writes directly to the target repository's default
    branch.
-   Different agent access methods must converge on equivalent canonical
    changes and policy outcomes.

This is one core per module, not one shared execution core across both
modules. Shared policy primitives and test fixtures may be reused, but
Tool Bridge and Build Branch retain distinct responsibilities and
execution contracts.

**Production disposition:** do not begin unrestricted production
implementation yet. First close the decisions and security gates below.
A working POC is required for all six module/route combinations.

## 2. Findings and required corrections

  -----------------------------------------------------------------------
  Priority                Finding                 Required disposition
  ----------------------- ----------------------- -----------------------
  Critical                Agent classes and       Separate capability
                          transport routes are    classification from
                          conflated in correction transport naming.
                          note §1.5.              

  Critical                A repository-scoped     Require enforceable
                          Class A installation    branch/ref restrictions
                          token is not            and prove them on the
                          branch-scoped. Without  selected GitHub plan.
                          enforced branch/ref     Otherwise do not enable
                          restrictions, it may    this Class A design.
                          write to the            
                          submissions             
                          repository's default    
                          branch or other refs.   

  Critical                The engineering note    Deployment credentials
                          says Cloudflare         must remain in a
                          deployment credentials  protected backend
                          are put in the app.     provisioning/secret
                                                  environment, never in
                                                  the Android package or
                                                  ordinary app storage.

  Critical                `ChangeSet.baseSha`     Model both repository
                          does not distinguish    identities and both
                          the real target         SHAs explicitly.
                          repository base from    
                          the submissions         
                          repository seed base.   

  Critical                `SubmissionExecutor`    Define the complete
                          exposes only `validate` lifecycle in the
                          and `apply`, while the  core/orchestrator
                          governing lifecycle     contract.
                          also requires policy,   
                          approval, read-back and 
                          audit.                  

  High                    GET-based write         Treat this as an
                          operations conflict     explicit protocol
                          with the normal safe,   exception with
                          read-only semantics of  documented risk and
                          HTTP GET.               controls, or redesign
                                                  the route. Do not
                                                  assume chunking makes
                                                  it safe.

  High                    Payload size, file      Freeze a common
                          count, diff size,       capability envelope
                          request count and quota before route
                          limits are unset.       implementation.

  High                    The approval models are Preserve per-write
                          not clearly separated.  approval for Tool
                                                  Bridge; use immutable,
                                                  exact-content ChangeSet
                                                  approval for Build
                                                  Branch.

  High                    Class A gateway failure Specify atomic key
                          recovery and token      consumption,
                          revocation are          idempotency,
                          incomplete.             ambiguous-timeout
                                                  handling and
                                                  revocation.

  High                    Core contracts omit     Complete contracts
                          important repository,   before implementation.
                          branch, provenance and  
                          immutable-content       
                          identity fields.        

  Medium                  Class A tests do not    Expand security tests
                          cover default-branch    and evidence.
                          pushes, tags, arbitrary 
                          refs, credential        
                          leakage and gateway     
                          replay edge cases.      
  -----------------------------------------------------------------------

### 2.1 Capability classes versus transport adapters

Retain the capability definitions from the Class A engineering note:

-   **Class A:** can run shell, Git and curl.
-   **Class B:** can open HTTPS GET links only.
-   **Class C:** can return text only.

These are agent capability classes, not transport names.

Use distinct transport adapter identifiers:

  -----------------------------------------------------------------------
  Module                  Adapter                 Meaning
  ----------------------- ----------------------- -----------------------
  Tool Bridge             `TB-LOOPBACK`           Local curl/HTTP access
                                                  to the phone's bounded
                                                  bridge endpoint.

  Tool Bridge             `TB-RELAY-GET`          GET-link interaction
                                                  through the relay.

  Tool Bridge             `TB-PASTE`              Pasted structured
                                                  operation request and
                                                  copied result.

  Build Branch            `BB-SUBMISSION-REPO`    Class A pushes to an
                                                  isolated task
                                                  submissions repository;
                                                  Gitana ingests the
                                                  exact submitted commit.

  Build Branch            `BB-RELAY-GET`          Class B content
                                                  assembled through the
                                                  relay.

  Build Branch            `BB-PASTE`              Class C structured text
                                                  or unified diff
                                                  submission.
  -----------------------------------------------------------------------

The three adapters within each module must produce the same canonical
module request. They do not have to use the same transport protocol.

### 2.2 Distinct approval models

**Tool Bridge:** every write remains subject to operator approval. A
session grant defines the repository, branch, paths, permitted
operations and expiry; it does not silently authorise every future
write. Delete and branch creation remain opt-in per session and off by
default.

**Build Branch:** an exact ChangeSet is validated and presented for
approval. Approval binds to the exact content digest, target repository
and base, policy version, approver, time and expiry. Any content change
after approval invalidates that approval. The core applies only the
approved immutable ChangeSet.

### 2.3 Class A credential and branch security

A GitHub installation token restricted to one repository and Contents
write permission is still not inherently restricted to one branch. A
branch protection/ruleset control must be enforced, not merely
recommended. The selected plan must support the required protection of
the default branch and restrictions on other refs. If the selected plan
cannot enforce the required controls, Class A must remain disabled or
use a different mediated-write architecture.

The Agent App must be separate from the Gitana App. The Agent App's
private key is held only by the token gateway. The Gitana App's private
key is held only by the trusted Gitana execution environment. Neither
key belongs in the Android client.

The Cloudflare deployment token is a provisioning secret, not an
application credential. It must not be shipped in the Android app or
stored in ordinary Android preferences. Use a protected backend secret
store or a controlled deployment process.

Use least-privilege GitHub permissions. In particular, evaluate GitHub's
`repository_creation:write` permission instead of broad Administration
permission when creating submissions repositories. Retain only
permissions proven necessary for seed, restriction, archive and transfer
operations.

### 2.4 GET route risk

HTTP GET is defined as a safe method and is expected not to cause the
requested state change. A GET endpoint that appends chunks, seals a
submission or commits a write is therefore a deliberate protocol
exception. One-time signed capabilities, expiry, replay protection,
digest checks, no-store/no-cache controls, strict quotas and explicit
operator policy are necessary but do not remove the semantic mismatch.

The route may be prototyped, but production approval requires an
explicit owner decision accepting the exception and a documented threat
analysis. If the exception is not accepted, Class B needs a different
interaction mechanism or must be declared unsupported for writes.

### 2.5 Build Engine reuse boundary

The Build Engine material in Appendix 5 is a design reference, not
production-ready code. The correction note states that its gateways are
TypeScript, Gitana's core is Kotlin, the write gateway is not deployed,
and no tests were run during the review. Rebuild and independently test
the required behaviour in Gitana's architecture. Do not import an
unverified gateway as a production dependency.

## 3. Owner decisions required before implementation

Phase 0 must record explicit decisions for all of the following:

1.  Confirm capability classes A/B/C and approve separate
    module-specific adapter names.
2.  Approve session authority replacing task-directory authority in Tool
    Bridge.
3.  Confirm that a task may open a session but is not itself the
    permission boundary.
4.  Approve the Build Branch exact-ChangeSet approval model and removal
    of direct agent push to the real target repository.
5.  Confirm the Class A submissions-repository architecture, subject to
    branch/ref enforcement.
6.  Decide whether the GET-write exception is acceptable for Class B.
7.  Select a GitHub plan and prove the required private-repository
    branch/ref controls.
8.  Approve the separate Agent App and Gitana App, including minimum
    permissions.
9.  Decide where gateway secrets and Cloudflare deployment credentials
    are held.
10. Set the common payload envelope and route-specific quotas.
11. Define retention and archive/deletion policy for submissions
    repositories, task keys, audit records and staged content.
12. Approve the POC test repository and the real-device/real-agent test
    arrangement.

A decision may be "reject" or "defer"; it must not be silently treated
as approved.

------------------------------------------------------------------------

# Part II --- Overview implementation plan

## 4. Programme structure

The programme consists of exactly eight phases. Each phase is a
standalone implementation task with its own context, scope, outputs and
acceptance criteria. A phase may depend on an earlier phase's approved
outputs, but its task package must carry enough context to be handed to
an agent independently.

  ---------------------------------------------------------------------------------
  Phase             Name              Primary result       Main scope
  ----------------- ----------------- -------------------- ------------------------
  0                 Decision closure  Approved             Resolve owner decisions,
                    and baseline      architecture         inspect current code,
                                      decision record and  define constraints and
                                      verified baseline    test environment.

  1                 Canonical         Stable request,      Define the two module
                    contracts and     session, ChangeSet,  cores, shared policy
                    policy foundation approval and audit   primitives, canonical
                                      contracts            paths, digests, limits
                                                           and error model.

  2                 Tool Bridge       Corrected            Replace task-path grants
                    session core and  session-authorised   with session grants;
                    loopback adapter  Tool Bridge through  implement the common
                                      loopback             pipeline and prove route
                                                           A.

  3                 Build Branch      Canonical ChangeSet  Move existing delivery
                    submission core   delivery through     behind
                    and paste adapter Class C              `SubmissionExecutor`;
                                                           implement immutable
                                                           approval and target PR
                                                           delivery.

  4                 Tool Bridge paste Class C Tool Bridge  Parse, validate and
                    adapter           operation path       execute pasted
                                                           structured requests
                                                           through the same Bridge
                                                           core.

  5                 Class B relay     Tool Bridge and      Implement bounded,
                    adapters          Build Branch GET     integrity-checked
                                      relay paths          assembly and read-back;
                                                           resolve GET safety
                                                           exception.

  6                 Build Branch      Isolated submissions Implement Agent App,
                    Class A           repository and token Gitana App separation,
                    submissions       gateway              task-key exchange,
                    architecture                           exact-commit ingestion
                                                           and transfer.

  7                 Six-path POC,     Evidence-backed      Real-device/real-agent
                    parity and        acceptance of all    POC, adversarial tests,
                    release hardening six paths            parity checks,
                                                           operational controls and
                                                           release decision.
  ---------------------------------------------------------------------------------

## 5. Required route matrix

  Module         Class A                Class B          Class C
  -------------- ---------------------- ---------------- ------------
  Tool Bridge    `TB-LOOPBACK`          `TB-RELAY-GET`   `TB-PASTE`
  Build Branch   `BB-SUBMISSION-REPO`   `BB-RELAY-GET`   `BB-PASTE`

The Class A Tool Bridge route is a bounded curl/HTTP interface to the
Tool Bridge core. It is not the Build Branch submissions-repository
mechanism. Build Branch Class A is the isolated Git submission flow.

## 6. Programme-wide invariants

Every phase must preserve these invariants:

1.  One execution core per module.
2.  Route adapters translate only; they do not call GitHub.
3.  Only the module core uses Gitana's target-repository credentials.
4.  No agent has credentials for the real target repository.
5.  No route writes to the default branch.
6.  Tool Bridge writes require per-write approval.
7.  Build Branch applies only an exact, approved ChangeSet.
8.  Every write is validated against a versioned, default-deny policy.
9.  Read-back verifies the result against the intended content.
10. Every decision and outcome is auditable without logging secrets.
11. Ambiguous, incomplete or unverifiable input fails closed.
12. The operator retains acceptance and merge authority.

------------------------------------------------------------------------

# Part III --- Complete phase implementation plans

# Phase 0 --- Decision closure and baseline

**Task ID:** `GITANA-REMEDIATION-P0`\
**Type:** Architecture and implementation-readiness task\
**Goal:** Convert the two authoritative proposals into an approved,
internally consistent implementation baseline. No production feature
implementation is authorised in this phase.

## 0.1 Context

The correction note and Class A engineering note supersede conflicting
existing design decisions. They are proposals and state that no new code
has been changed, deployed or tested. The implementation team must not
infer approval from the existence of either note.

The two modules have separate responsibilities and separate cores. Each
module must support three agent capability classes through
module-specific adapters.

## 0.2 Scope

In scope:

-   Inspect the current Tool Bridge and Build Branch implementation and
    relevant specifications.
-   Verify the stated starting points, including `RequestPipeline`,
    `DeliveryPipeline`, `GitDataCommitter`, `GrantRules.kt` and relay
    limits.
-   Record the current source revision and test baseline.
-   Resolve the owner decisions listed in §3.
-   Establish a decision record, risk register and implementation
    constraints.
-   Confirm the GitHub and Cloudflare account/plan capabilities needed
    for the proposed architecture.
-   Define the POC repository and test agents/devices.

Out of scope:

-   Production feature coding.
-   Deploying a live token gateway.
-   Issuing real Class A task keys or agent tokens.
-   Enabling real-repository writes.

## 0.3 Implementation steps

1.  Identify the exact repository commit to be used as the remediation
    baseline.
2.  Inventory current Tool Bridge and Build Branch modules, entry
    points, pipelines, provider boundaries, relay code, persistence and
    tests.
3.  Trace all current GitHub calls and identify every location that can
    write to a repository.
4.  Verify whether route adapters currently bypass the intended core.
5.  Confirm the exact existing behaviour of `RequestPipeline`,
    `DeliveryPipeline` and `GitDataCommitter`; do not rely solely on the
    correction note's code-reading summary.
6.  Record the A/B/C capability definitions and approve the six adapter
    identifiers in §4 and §5.
7.  Decide Tool Bridge session authority, optional task association,
    approved paths, branch rules, expiry and operation grants.
8.  Decide Build Branch target-base versus staging-base identity and
    exact approval semantics.
9.  Test the intended GitHub App permission model against a disposable
    private organisation/repository.
10. Verify the selected GitHub plan can enforce default-branch
    protection and the required restrictions on submissions refs. Record
    screenshots/API evidence and the exact rules.
11. Decide whether Class B GET writes are accepted as a protocol
    exception. If not accepted, record the alternative or mark Class B
    writes blocked.
12. Decide the Cloudflare secret custody and deployment process.
    Explicitly prohibit deployment credentials in the Android app.
13. Set the common payload envelope: maximum file count, per-file bytes,
    total bytes, diff bytes, path length, number of chunks, requests per
    submission, concurrent sessions and retention.
14. Define the POC fixture: one existing text file modified, one new
    text file added, one target base SHA, and a private test repository.
15. Record all approvals, rejected options, deferred decisions and
    unresolved risks in an Architecture Decision Record.

## 0.4 Deliverables

-   Approved remediation Architecture Decision Record.
-   Current-code baseline inventory with commit SHA.
-   Current write-path and credential-flow diagrams.
-   Six-adapter route matrix.
-   GitHub App permission and branch/ref enforcement proof.
-   Cloudflare credential custody decision.
-   Common payload/quotas decision.
-   POC test plan and test repository identity.
-   Updated risk register.

## 0.5 Acceptance criteria

-   Every owner decision in §3 has an explicit disposition and approver.
-   Current code facts have been verified against the selected
    repository commit.
-   No unresolved critical security decision is treated as approved.
-   The selected GitHub plan can enforce the Class A staging
    repository's required branch/ref controls, or Class A is explicitly
    deferred.
-   The GET-write decision is explicit.
-   Payload and quota limits are numeric and recorded.
-   No production code or credential has been deployed as part of this
    phase.

## 0.6 Handoff package

The phase is complete only when its deliverables can be handed to
another agent as a standalone task package. Include repository URL,
exact base commit, relevant file paths, decision record, test commands
and links to the two authoritative notes.

------------------------------------------------------------------------

# Phase 1 --- Canonical contracts and policy foundation

**Task ID:** `GITANA-REMEDIATION-P1`\
**Type:** Contract and policy implementation task\
**Goal:** Define and implement stable canonical contracts for both
module cores so every adapter converges on the same policy and execution
semantics.

## 1.1 Context

Tool Bridge and Build Branch each have one core. They must not be
collapsed into a single cross-module executor. They may share small,
deterministic policy primitives and test fixtures where doing so does
not create hidden coupling.

Tool Bridge accepts bounded repository operations under an
operator-approved session. Build Branch accepts a complete proposed
ChangeSet and delivers it only after exact-content approval.

## 1.2 Scope

Implement or specify:

**Tool Bridge contracts** - `SessionGrant` - `OperationRequest` -
`OperationResult` - policy decision and approval records - audit event -
stable error/result taxonomy

**Build Branch contracts** - `ChangeSet` - `FileChange` -
`ValidationResult` - `AcceptedChangeSet` - `DeliveryResult` - approval
record - audit event

**Shared deterministic primitives** - canonical repository identity -
canonical branch/ref identity - path validation and normalization -
content hashing and canonical digest construction - quota enforcement -
policy version identification - safe error classification

## 1.3 Required contract decisions

### Tool Bridge `SessionGrant`

At minimum, bind:

-   session ID;
-   operator identity/approval reference;
-   target repository identity;
-   session branch;
-   approved base branch/read scope;
-   canonical approved path set;
-   permitted operation set;
-   expiry;
-   optional task ID as an audit label;
-   policy version;
-   session state/revocation status.

The session, not the task, is the authority boundary. A task may create
or open a session, but task identity alone does not grant repository
access.

### Build Branch `ChangeSet`

The proposed `ChangeSet` is incomplete if it contains only `taskId`,
`baseSha`, `changes` and `message`.

At minimum, distinguish:

-   task ID;
-   target repository identity;
-   target base branch/ref;
-   target repository base SHA;
-   staging repository identity, when applicable;
-   staging repository seed/base SHA, when applicable;
-   submitted commit SHA and parent/ancestry evidence, when applicable;
-   canonical file changes;
-   exact content digest;
-   route/provenance identifier;
-   policy version;
-   message and metadata.

A target base SHA and a staging repository base SHA are not
interchangeable. The core must know which repository each SHA belongs
to.

`FileChange` must define add, modify and delete semantics, content
encoding, path, size, file mode handling and rename treatment. If rename
is unsupported, reject it rather than silently converting it.

### Approval and digest

The approved record must bind to the exact target repository, target
base, canonical file list, content digest, policy version, approver,
approval time and expiry. The digest algorithm and canonical
serialization must be specified, versioned and covered by test vectors.

### Complete lifecycle

Both cores must make the full lifecycle observable:

`validate → policy check → approval enforcement → apply → read-back verification → audit`

Tool Bridge performs approval for each write. Build Branch validates and
stages a ChangeSet, obtains approval for the immutable exact content,
then applies that accepted content.

## 1.4 Implementation steps

1.  Create contract definitions in the appropriate module-owned
    packages.
2.  Define canonical repository and ref identifiers; do not rely on
    display names.
3.  Define path canonicalization and reject traversal, ambiguous
    separators, case collisions and Unicode collisions.
4.  Define the default-deny policy interface and version identifier.
5.  Define deterministic ChangeSet serialization and digest test
    vectors.
6.  Define approval state transitions, expiry and revocation behaviour.
7.  Define idempotency keys and duplicate-request behaviour.
8.  Define typed failure results for invalid input, denied policy,
    missing approval, stale base, expired grant, digest mismatch, quota
    breach, provider failure and read-back mismatch.
9.  Define audit event schemas that exclude tokens, private keys and
    task secrets.
10. Add unit tests and shared contract fixtures.
11. Document which shared primitives are safe to reuse and which
    execution behaviours remain module-specific.

## 1.5 Deliverables

-   Versioned Tool Bridge contract definitions.
-   Versioned Build Branch contract definitions.
-   Canonical path and digest specification.
-   Policy and approval state models.
-   Error/result taxonomy.
-   Audit event schema.
-   Contract test vectors and automated tests.
-   Updated module architecture diagrams.

## 1.6 Acceptance criteria

-   A request from any adapter can be represented without losing
    repository, branch, path, operation or content identity.
-   The two base SHAs in Class A are unambiguous.
-   The same logical ChangeSet produces the same digest regardless of
    adapter.
-   Any path ambiguity or unhandled file type is rejected.
-   Approval becomes invalid when bound content or policy identity
    changes.
-   Both module lifecycle contracts explicitly cover all six stages.
-   No route adapter is given GitHub credentials or a GitHub client
    dependency.

## 1.7 Handoff package

Include the contract source, schemas, test vectors, policy examples,
exact package paths, build/test commands and Phase 0 decision record.
This phase must be independently reviewable without relying on verbal
explanations.

------------------------------------------------------------------------

# Phase 2 --- Tool Bridge session core and loopback adapter

**Task ID:** `GITANA-REMEDIATION-P2`\
**Type:** Tool Bridge implementation task\
**Goal:** Implement session-based repository authority in Tool Bridge
and prove the loopback/curl route uses the single authoritative Bridge
execution core.

## 2.1 Context

The current `GrantRules.kt` behaviour is described as task-directory
constrained. The authoritative correction is that sessions define
repository, branch, paths, operations and expiry. The task becomes an
audit label. Writes may occur in operator-approved locations such as
`app/**`, not only `tasks/<task-id>/**`.

The existing `RequestPipeline` is reported to serve loopback and relay
and should be extended where appropriate rather than replaced without
cause.

## 2.2 Scope

-   Session grant creation, validation, expiry and revocation.
-   Approved path and operation enforcement.
-   Read scope for session branch and optionally approved base branch.
-   Write scope limited to the session branch and approved paths.
-   Opt-in delete and branch creation, both disabled by default.
-   Per-write operator approval.
-   Loopback route adapter to canonical `OperationRequest`.
-   Core execution, read-back and audit.
-   Protected-path enforcement.

Out of scope:

-   Tool Bridge relay GET adapter.
-   Tool Bridge paste adapter.
-   Build Branch changes.
-   Agent-held GitHub credentials.

## 2.3 Implementation steps

1.  Trace and document the existing `RequestPipeline` and
    `GrantRules.kt` call graph.
2.  Introduce the Phase 1 `SessionGrant` contract.
3.  Implement session lifecycle: create, activate, expire, revoke and
    inspect.
4.  Bind every session to one target repository, branch, approved path
    set, operation set and expiry.
5.  Support reads from the session branch and, only when explicitly
    approved, the base branch.
6.  Restrict writes to the session branch; never permit writes to the
    default branch.
7.  Enforce protected paths independently of the session's broad path
    grants.
8.  Make delete and branch creation explicit session options, off by
    default.
9.  Implement per-write approval immediately before apply. Approval must
    identify the exact operation and content digest.
10. Ensure the loopback adapter only parses/translates the request and
    invokes `BridgeExecutor`.
11. Ensure the core performs validation, policy, approval, GitHub
    operation, read-back and audit.
12. Add path traversal, Unicode/case collision, protected path, expiry,
    revocation and branch escape tests.
13. Add tests proving an `app/**` grant permits an approved change under
    `app/` and denies an otherwise identical change outside it.
14. Confirm the local loopback binding and authentication boundary; do
    not expose the endpoint to arbitrary network interfaces.
15. Verify no direct GitHub call exists in the route adapter.

## 2.4 Deliverables

-   Session-authority implementation.
-   Updated `GrantRules.kt` or its approved replacement.
-   `BridgeExecutor` implementation.
-   `TB-LOOPBACK` adapter.
-   Session lifecycle and per-write approval tests.
-   Protected-path and path-normalization tests.
-   Audit evidence and updated Tool Bridge documentation.

## 2.5 Acceptance criteria

-   A session, not a task directory, defines the permission boundary.
-   An operator-approved path such as `app/**` works as specified.
-   Reads and writes obey their distinct branch rules.
-   Delete and branch creation are refused unless individually enabled.
-   Every write requires approval.
-   Expired or revoked sessions fail closed.
-   The same policy violation returns the same canonical denial reason.
-   Loopback route code contains no direct GitHub calls.
-   No operation can write to the default branch.
-   Read-back confirms the actual repository content matches the
    approved operation.

## 2.6 Handoff package

Include the session contract version, test repository and branch, exact
approved path examples, loopback invocation examples, expected
responses, audit examples with secrets removed, and reproducible
build/test commands.

------------------------------------------------------------------------

# Phase 3 --- Build Branch submission core and paste adapter

**Task ID:** `GITANA-REMEDIATION-P3`\
**Type:** Build Branch implementation task\
**Goal:** Move the existing Build Branch delivery behaviour behind one
`SubmissionExecutor` and make Class C structured text/unified diff the
first canonical ChangeSet route.

## 3.1 Context

The existing `DeliveryPipeline` and `GitDataCommitter` are identified as
the starting point. Build Branch's route C is the most direct initial
route because it can use the existing delivery checks without requiring
the Class A token gateway or Class B relay assembly.

The target repository must never be written by an agent. Gitana applies
only an accepted ChangeSet.

## 3.2 Scope

-   Canonical ChangeSet ingestion.
-   Strict structured-text and unified-diff parsing.
-   Validation and default-deny policy.
-   Exact-content approval.
-   Immutable `AcceptedChangeSet`.
-   Application to a new branch from the approved target base.
-   Pull request creation with explicit base and head.
-   Read-back verification and audit.
-   Existing delivery pipeline integration.

Out of scope:

-   Class A submissions repository and token gateway.
-   Class B relay assembly.
-   Agent direct push to the target repository.
-   Automatic merge.

## 3.3 Implementation steps

1.  Trace `DeliveryPipeline` and `GitDataCommitter`; record their
    current validation, commit and provider boundaries.
2.  Introduce the Phase 1 `ChangeSet` and `SubmissionExecutor`
    contracts.
3.  Move target-repository GitHub operations behind the executor/core.
4.  Implement strict Class C parsers for structured text and unified
    diff.
5.  Reject malformed patches, incorrect hunk counts, path traversal,
    duplicate paths, unsupported modes, binary content and ambiguous
    encodings.
6.  Canonicalize all parsed changes before policy evaluation and digest
    generation.
7.  Enforce target repository, target base branch/SHA, approved path
    scope, file type, size and change-type policy.
8.  Produce a validation result that includes the exact file list,
    digest, policy version and all denials.
9.  Present the complete validated ChangeSet for operator approval.
10. Persist an immutable `AcceptedChangeSet` binding exact content
    digest, target identity, base, policy version, approver, time and
    expiry.
11. On apply, recompute and compare the digest; refuse any mismatch or
    expired approval.
12. Create a new target branch from the approved base; refuse
    branch-name collisions.
13. Apply the exact accepted changes, commit through Gitana credentials
    and open a pull request with explicit base and head.
14. Do not enable auto-merge and do not write to the default branch.
15. Read back the resulting tree and compare it with the expected
    canonical tree/digest.
16. Record the complete audit trail.
17. Add tests for stale target base, changed approved content, branch
    collision, policy refusal and provider failure.

## 3.4 Required executor lifecycle

The public contract may expose separate methods, but the authoritative
orchestration must cover:

-   parse/ingest;
-   validate;
-   policy check;
-   approval request and approval verification;
-   immutable acceptance;
-   apply;
-   read-back verification;
-   audit.

`validate()` and `apply()` alone are not a sufficient architectural
contract unless the omitted lifecycle is explicitly owned by a core
orchestrator.

## 3.5 Deliverables

-   `SubmissionExecutor` and core orchestration.
-   Canonical ChangeSet parser/normalizer.
-   `BB-PASTE` adapter.
-   Immutable approval persistence.
-   Target branch and PR delivery implementation.
-   Read-back verification.
-   Unit, integration and security tests.
-   Updated Build Branch architecture and operator documentation.

## 3.6 Acceptance criteria

-   Structured text and unified diff produce the same canonical
    ChangeSet when semantically equivalent.
-   Malformed or ambiguous input is refused.
-   The same policy violation produces the same denial reason.
-   Content changed after approval is not applied.
-   The resulting target branch is created from the approved target
    base.
-   A pull request is opened with explicit base and head.
-   No agent credential or route adapter writes to the target
    repository.
-   The default branch remains untouched.
-   Read-back verifies the resulting tree.
-   All outcomes are auditable without secrets.

## 3.7 Handoff package

Include canonical input examples, malformed examples, expected digest
test vectors, approval record examples, test repository/base SHA, PR
evidence and reproducible test commands.

------------------------------------------------------------------------

# Phase 4 --- Tool Bridge paste adapter

**Task ID:** `GITANA-REMEDIATION-P4`\
**Type:** Tool Bridge adapter implementation task\
**Goal:** Implement Class C pasted structured operations through the
existing Tool Bridge core without introducing a second execution path.

## 4.1 Context

The correction note reports no paste-in adapter in the current Tool
Bridge implementation. The adapter must convert pasted structured text
into the same `OperationRequest` used by loopback. It must not interpret
pasted text as permission or bypass session policy.

## 4.2 Scope

-   Structured text input and validation.
-   Session reference resolution.
-   Canonical `OperationRequest` construction.
-   Operator review and per-write approval.
-   Core execution and result rendering/copy-back.
-   Input/output size limits and audit.

Out of scope:

-   Direct GitHub calls from the adapter.
-   New permission semantics.
-   Relay GET.
-   Build Branch submission handling.

## 4.3 Implementation steps

1.  Define the exact Class C request envelope using Phase 1 contracts.
2.  Require an existing valid session reference; pasted text cannot
    create or expand a grant.
3.  Parse strictly and reject unknown fields, duplicate keys,
    unsupported encodings and malformed content.
4.  Resolve repository, branch and session only from trusted session
    state, not from untrusted pasted overrides.
5.  Construct the same canonical `OperationRequest` used by
    `TB-LOOPBACK`.
6.  Display the operation summary, exact paths, operation types and
    content digest before approval.
7.  Require per-write operator approval.
8.  Invoke `BridgeExecutor`; do not call GitHub from the paste adapter.
9.  Return a deterministic result that can be copied back to the agent.
10. Ensure output redacts credentials, internal secrets and sensitive
    provider responses.
11. Enforce Phase 0 payload limits.
12. Add parser fuzzing, malformed input, replay and session-expiry
    tests.
13. Run the same logical operation through loopback and paste and
    compare resulting repository trees and policy decisions.

## 4.4 Deliverables

-   `TB-PASTE` adapter.
-   Structured request format and examples.
-   Operator review/approval surface.
-   Copy-back result format.
-   Parser and route-parity tests.
-   Updated Tool Bridge documentation.

## 4.5 Acceptance criteria

-   Pasted input cannot grant itself repository, branch, path or
    operation authority.
-   The same logical request produces the same core request as loopback.
-   The same policy violation receives the same denial reason.
-   All writes require per-write approval.
-   The adapter has no GitHub client or direct provider access.
-   Malformed, oversized, expired and replayed inputs fail closed.
-   The loopback and paste routes produce equivalent repository results
    for the common test change.

## 4.6 Handoff package

Include the request envelope, sample agent handoff, operator approval
preview, copy-back result, route-parity test evidence and reproducible
test commands.

------------------------------------------------------------------------

# Phase 5 --- Class B relay adapters

**Task ID:** `GITANA-REMEDIATION-P5`\
**Type:** Cross-module route implementation task\
**Goal:** Implement both Class B relay adapters so GET-access-only
agents can submit the same logical operations/changes as the other
classes, subject to the explicit GET-write decision.

## 5.1 Context

The correction note identifies a 2,048-byte relay parameter limit and no
confirmed assembly of larger content. The Build Engine reference
describes chunked write operations, hashes and safe replay handling, but
its gateway is not deployed and its checks have not been independently
reproduced in Gitana.

The Tool Bridge relay and Build Branch relay adapter must each feed
their own module core.

## 5.2 Scope

Tool Bridge: - GET relay request parsing. - Bounded operation/content
assembly. - Session grant resolution. - Conversion to
`OperationRequest`. - Bridge core execution and result retrieval.

Build Branch: - GET relay content assembly. - Chunk validation and
canonical reconstruction. - Conversion to `ChangeSet`. - Submission core
validation, approval and apply.

Common: - signed/expiring capabilities; - chunk hashes; - replay and
idempotency; - quotas; - cache controls; - incomplete-upload cleanup; -
read-back and audit.

Out of scope:

-   Agent App token gateway.
-   Direct GitHub calls from the relay.
-   Unreviewed reuse of Build Engine code.
-   Increasing quotas beyond Phase 0 approval.

## 5.3 Implementation steps

1.  Confirm the Phase 0 decision accepting the GET-write protocol
    exception. If absent, stop the write implementation and report the
    blocking decision.
2.  Document the relay threat model, including URL leakage, browser
    prefetch, crawlers, caches, logs, replay and link sharing.
3.  Define signed, scoped, expiring capabilities that bind the intended
    module, session/task, repository, branch/base, operation, content
    digest, quota and expiry.
4.  Define a chunk protocol with sequence number, total chunks,
    per-chunk hash, total content hash, maximum chunk size and maximum
    aggregate size.
5.  Make chunk assembly deterministic and reject missing, duplicated,
    reordered, conflicting or oversized chunks.
6.  Use atomic state transitions for create, append, seal and consume.
7.  Enforce one-time or explicitly idempotent replay semantics. A replay
    must never apply different content.
8.  Apply strict no-store/no-cache headers and prevent URL or capability
    values from entering ordinary application logs, analytics or audit
    text.
9.  Ensure incomplete uploads expire and are securely discarded
    according to the retention policy.
10. For Tool Bridge, resolve a valid session and build an
    `OperationRequest`; the relay adapter must not decide permissions.
11. For Build Branch, reconstruct a canonical ChangeSet and send it to
    `SubmissionExecutor`; the relay adapter must not approve or apply
    it.
12. Add request signing, expiry, replay, race, partial upload, chunk
    substitution and digest mismatch tests.
13. Verify large-file support against the Phase 0 common size envelope.
14. Test concurrent requests and interrupted transfers.
15. Independently reimplement and test required Build Engine concepts in
    Kotlin; do not treat its staging status as Gitana production
    evidence.
16. Record the residual risk of using GET for state-changing operations
    and obtain explicit owner sign-off before production enablement.

## 5.4 Deliverables

-   `TB-RELAY-GET` adapter.
-   `BB-RELAY-GET` adapter.
-   Versioned chunk/upload protocol.
-   Capability-signing and replay-control implementation.
-   Relay quota and cleanup controls.
-   Security test suite and threat assessment.
-   Explicit GET exception acceptance record or documented production
    block.

## 5.5 Acceptance criteria

-   The same logical Tool Bridge operation produces the same result
    through loopback and relay.
-   The same logical Build Branch ChangeSet produces the same digest
    through paste and relay.
-   Chunks cannot be substituted, reordered or replayed to change
    accepted content.
-   Incomplete or ambiguous uploads fail closed.
-   All configured quotas are enforced.
-   No relay adapter calls GitHub.
-   No relay-held GitHub credential exists.
-   The GET-write exception has an explicit owner decision and
    documented residual risk.
-   The route is not declared production-ready solely on the basis of a
    successful happy-path POC.

## 5.6 Handoff package

Include the protocol specification, signed-link examples with dummy
values, chunk test vectors, threat model, quota table, failure/retry
examples, audit examples and route-parity evidence.

------------------------------------------------------------------------

# Phase 6 --- Build Branch Class A submissions architecture

**Task ID:** `GITANA-REMEDIATION-P6`\
**Type:** Build Branch Class A security and integration task\
**Goal:** Implement the isolated per-task submissions repository,
one-time task-key exchange, short-lived Agent App token and exact-commit
ingestion into the canonical Build Branch ChangeSet pipeline.

## 6.1 Context

Class A agents can run shell, Git and curl. They receive a short-lived
installation token scoped to one private task submissions repository,
not the real target repository. Gitana inspects the submitted commit,
applies policy, obtains operator approval and transfers only the
approved content to a new branch in the real target repository.

The Agent App and Gitana App are separate. The agent must never receive
the Gitana App credential or a credential for the real target
repository.

## 6.2 Scope

-   Dedicated submissions organisation.
-   One private submissions repository per task.
-   Agent App and Gitana App separation.
-   Token gateway and task-key state machine.
-   Short-lived, repository-scoped installation token.
-   Class A script/handoff.
-   Exact commit and tree ingestion.
-   Policy validation and immutable approval.
-   Gitana-side transfer and PR creation.
-   Archive and revocation lifecycle.

Out of scope:

-   Agent direct push to the real target repository.
-   Automatic merge.
-   Cloudflare deployment credentials in Android.
-   Agent access to other submissions repositories.
-   Workflow execution from untrusted submissions.

## 6.3 Security architecture requirements

1.  The Agent App is installed only on the dedicated submissions
    organisation.
2.  The Agent App private key is held only by the token gateway's
    protected secret store.
3.  The Gitana App has a separate identity and private key. It is never
    used to mint Agent App tokens.
4.  The Gitana App has only the permissions required to
    create/seed/restrict/archive submissions repositories and to create
    target branches/PRs.
5.  Evaluate `repository_creation:write` instead of broad Administration
    permission for repository creation.
6.  The installation token is restricted to the one task repository and
    Contents write permission.
7.  The task repository is isolated per task; the agent cannot choose
    its repository.
8.  Default branch and all non-agent refs must be protected by
    enforceable rules. The required plan and ruleset must be verified.
    If the restriction cannot be enforced, Class A is blocked.
9.  GitHub Actions is disabled for the submissions organisation. The
    policy rejects workflow paths and other protected files regardless.
10. The Cloudflare deployment token remains in a protected provisioning
    environment and is never shipped to Android.
11. Gitana's target-repository credential remains in the trusted Gitana
    execution environment.
12. The token gateway fails closed on Durable Object, GitHub, signing or
    storage failure.

## 6.4 Implementation steps

### A. Submissions repository lifecycle

1.  Implement creation of a private repository per task.
2.  Seed only the files required for that task.
3.  Record the real target repository identity, target base branch and
    target source SHA.
4.  Separately record the submissions repository identity and seed/base
    SHA.
5.  Apply branch/ref protections before issuing any task key.
6.  Verify Actions is disabled and the Agent App installation is limited
    to the submissions organisation.
7.  Record repository ID, installation ID, task ID, source SHAs, branch
    name and lifecycle state.
8.  Define expiry, archive and cleanup behaviour.

### B. Task-key state machine and gateway

9.  Implement operator-only high-entropy task-key issuance.
10. Store only a cryptographic hash of the key and compare in constant
    time.
11. Bind the key to task ID, repository ID, exact allowed branch,
    submissions base SHA, expiry and one-use state.
12. Implement an atomic Durable Object state transition so concurrent
    claims cannot mint multiple tokens.
13. Use the Agent App identity---not the Gitana App---to create the
    installation token.
14. Set `repository_ids` to the single task repository and narrow
    permissions to Contents write.
15. Return only the installation token as a non-cacheable response;
    never log the task key, JWT or installation token.
16. Define ambiguous failure handling. If GitHub minted a token but the
    gateway cannot safely return it or persist the state, attempt
    revocation and burn the task key. Require a new operator-issued key
    for recovery.
17. Implement task-key revoke, token revoke, expiry and alert paths.
18. Apply rate limits and generic error responses.

### C. JWT and secret handling

19. Use RS256 and GitHub's documented JWT claims: `iat` approximately 60
    seconds in the past, `exp` no more than ten minutes ahead, and `iss`
    using the App client ID (recommended) or App ID.
20. Import the PKCS#8 key securely and test signing with a throwaway
    key.
21. Measure actual Worker CPU use on the selected plan. The current
    Cloudflare Free limit is 10 ms CPU per request; do not assume
    signing fits without measurement.
22. Keep private keys and deployment credentials in backend secrets.
    Define rotation, revocation and recovery procedures.

### D. Agent script and capability qualification

23. Validate `REPO`, `BASE_SHA`, `BRANCH` and `RELAY` against strict
    formats and trusted values from the task brief.
24. Pin the relay origin to an approved HTTPS host; do not accept an
    arbitrary URL from untrusted task content.
25. Ensure the script never enables shell tracing and never prints
    credentials.
26. Use a credential helper that does not persist the token to disk;
    verify cleanup and token revocation.
27. Add network timeouts and clear failure reporting.
28. Confirm the agent branch exactly matches the branch bound to the
    task key.
29. Run the capability check without real credentials before assigning
    Class A.
30. Treat any unproven command, network capability or sandbox
    restriction as unverified; do not invent results.

### E. Exact-commit ingestion and transfer

31. Gitana reads the submitted tip by immutable commit SHA using Gitana
    credentials.
32. Verify the submitted commit belongs to the expected submissions
    repository and has the expected base/ancestry.
33. Compute the exact tree/diff against the recorded submissions seed
    SHA.
34. Inspect all changed paths and objects using GitHub API or safe Git
    plumbing; do not run hooks, submodules or untrusted build scripts.
35. Reject unsupported file types, symlinks, submodules, executable-bit
    changes, binary files, null bytes, collisions, traversal, protected
    paths, detected secrets and any incomplete/truncated inspection.
36. Enforce file count, file size, total size, diff size and
    commit-count quotas.
37. Convert the inspected result into the same canonical `ChangeSet`
    used by Class B and C.
38. Bind approval to target repository, target base SHA, staging
    repository ID, staging base SHA, submitted tip SHA, canonical diff
    digest, file list, policy version, approver, time and expiry.
39. Ignore later pushes. A changed tip requires a new validation and
    approval.
40. Before transfer, verify that no changed target path has changed
    since the recorded target source commit. If any has changed, stop
    for re-review.
41. Create a new target branch from the current approved target base,
    refusing an existing branch name.
42. Apply only the approved content, verify the resulting tree, and open
    a pull request with explicit base/head and approval/task
    identifiers.
43. Never auto-merge or write to the default branch.
44. Archive the submissions repository after the configured lifecycle
    point.

## 6.5 Required Class A tests

At minimum, test:

-   Two simultaneous claims using one task key produce exactly one
    token.
-   Expired, reused, revoked and unknown keys are refused.
-   A key cannot mint a token for another repository, including the real
    target repository.
-   The token cannot write to the default branch or prohibited refs.
-   The token expires and revocation prevents further pushes.
-   No token, JWT, private key or task key appears in logs or error
    bodies.
-   Every policy rule rejects its corresponding malicious or unsupported
    change.
-   A push after approval is ignored and cannot alter the accepted
    content.
-   A wrong staging base or invalid ancestry is refused.
-   A target file changed since the recorded source commit stops
    transfer.
-   Workflow paths and workflow-trigger attempts cannot execute.
-   Signing, GitHub, Durable Object and storage failures fail closed.
-   A failed or ambiguous token mint does not leave an untracked usable
    token.
-   Repository creation and archive operations use only the required
    Gitana App permissions.

## 6.6 Deliverables

-   Submissions organisation and repository lifecycle implementation.
-   Agent App and Gitana App configuration instructions.
-   Token gateway and atomic task-key state machine.
-   Class A agent script and capability qualification prompt.
-   Exact-commit ingestion and policy gate.
-   Immutable approval and transfer implementation.
-   Key/token rotation and revocation controls.
-   Security test evidence and operational runbook.

## 6.7 Acceptance criteria

-   A real Class A agent can complete one task against a disposable
    private target repository.
-   The agent can access only its task submissions repository.
-   The agent cannot write to the real target repository.
-   The agent cannot update the submissions default branch or prohibited
    refs.
-   Gitana transfers only the exact approved commit content.
-   Any post-approval content change requires new approval.
-   Target-path conflicts stop transfer.
-   A reviewed PR is created without automatic merge.
-   All required tests pass with recorded evidence.
-   Cloudflare deployment credentials and Gitana private keys never
    enter the Android app or agent environment.

## 6.8 Handoff package

Include the task repository ID, installation IDs (not secrets), target
and staging SHAs, branch ruleset evidence, dummy task-key flow, script,
capability-check output, test results, PR URL and redacted audit
evidence. Never include live keys or tokens.

------------------------------------------------------------------------

# Phase 7 --- Six-path POC, parity and release hardening

**Task ID:** `GITANA-REMEDIATION-P7`\
**Type:** End-to-end validation and release-gate task\
**Goal:** Prove that all six module/adapter paths deliver equivalent
results, enforce the same policy and meet the security and operational
requirements before production release.

## 7.1 Context

The correction note requires a working POC for both modules on all three
routes. The common change is deliberately text-only: modify one existing
text file, add a second text file and open a pull request.

A successful isolated route test is not sufficient. The POC must use a
real agent on a real device and record the resulting repository tree and
PR evidence.

## 7.2 Scope

Test all six paths:

1.  Tool Bridge --- `TB-LOOPBACK`.
2.  Tool Bridge --- `TB-RELAY-GET`.
3.  Tool Bridge --- `TB-PASTE`.
4.  Build Branch --- `BB-SUBMISSION-REPO`.
5.  Build Branch --- `BB-RELAY-GET`.
6.  Build Branch --- `BB-PASTE`.

Also test policy parity, approval integrity, failure behaviour, secret
handling, concurrency, restart/recovery and audit completeness.

## 7.3 Implementation and validation steps

1.  Freeze the test repository, base commit, approved paths, policy
    version and common text-only change.
2.  Record the real agent, device, app build, operating environment and
    route used for each run.
3.  Execute the common Tool Bridge operation through loopback, relay and
    paste.
4.  Compare the resulting repository trees and audit records.
5.  Execute the common Build Branch ChangeSet through submissions
    repository, relay and paste.
6.  Compare canonical ChangeSet digests, resulting file trees, target
    branches and pull requests.
7.  Run the same prohibited path, unsupported file type, oversized
    content, expired grant and stale base through every applicable
    route.
8.  Verify all routes return the same canonical denial reason for the
    same violation.
9.  Verify no adapter can call GitHub directly.
10. Verify Tool Bridge approval occurs for every write.
11. Verify Build Branch approval binds to the exact content and cannot
    be reused after a change.
12. Verify no route writes to the default branch.
13. Verify the Class A agent cannot access the target repository or
    another task's submissions repository.
14. Verify no secrets appear in logs, clipboard results, audit events,
    crash reports or agent output.
15. Exercise interrupted uploads, duplicate requests, concurrent key
    claims, relay replay and provider outages.
16. Verify restart/recovery of sessions, approvals, staged submissions
    and task lifecycle state.
17. Verify read-back after every successful write/transfer.
18. Review retention, repository archive, task-key revocation and token
    expiry.
19. Record any residual GET-write risk and confirm the owner acceptance
    remains valid.
20. Produce a release assessment with passed, failed, blocked and
    deferred criteria. Do not convert a failed test into a waiver
    without owner approval.

## 7.4 Required acceptance evidence

For each of the six paths, record:

-   module and adapter identifier;
-   agent capability class;
-   real agent and device;
-   app/build version and source commit;
-   date/time;
-   target repository identity;
-   target base branch and SHA;
-   staging repository/base/tip SHAs where applicable;
-   policy version;
-   canonical request or ChangeSet digest;
-   validation and approval evidence;
-   resulting file tree or tree digest;
-   read-back verification;
-   pull request URL where applicable;
-   audit record reference;
-   test outcome and any deviation.

## 7.5 Programme-wide pass criteria

The POC is complete only when:

1.  All six paths run with a real agent on a real device.
2.  The common test change produces the same intended file tree within
    each module.
3.  The same policy violation is refused on all applicable routes with
    the same canonical reason.
4.  No route adapter calls GitHub directly.
5.  Tool Bridge uses session authority and per-write approval.
6.  Build Branch applies only an immutable, approved ChangeSet.
7.  No agent writes to the target repository.
8.  No route writes to the default branch.
9.  Post-approval content changes are not applied.
10. Class A cannot cross its task repository boundary or bypass enforced
    ref restrictions.
11. All six paths have build, date, agent, device and PR evidence.
12. Read-back and audit are complete.
13. All critical security tests pass.
14. No unresolved critical issue is waived implicitly.

## 7.6 Release decision

The release report must classify each capability separately:

-   **Production-ready:** all applicable acceptance criteria pass and
    owner approval is recorded.
-   **POC-only:** the happy path works but security, scale, operational
    or protocol gates remain.
-   **Blocked:** a required decision, control or test is unresolved or
    failed.
-   **Deferred:** deliberately excluded from the current release with an
    owner-approved reason.

A successful Class A POC does not automatically approve Class B, and a
successful Build Branch route does not automatically approve Tool
Bridge. Each module and adapter must earn its own acceptance.

## 7.7 Deliverables

-   Six-path POC evidence pack.
-   Route-parity report.
-   Security and threat-test report.
-   Build and deployment evidence.
-   Audit and read-back evidence.
-   Residual risk register.
-   Production/POC-only/blocked/deferred decision for every adapter.
-   Updated operator and agent documentation.
-   Final release recommendation.

## 7.8 Acceptance criteria

Phase 7 is complete when the complete evidence pack exists, every
failure is dispositioned, all production gates have explicit owner
approval and the release report does not claim capabilities that have
only been demonstrated in a partial POC.

------------------------------------------------------------------------

# Part IV --- Cross-phase engineering rules

## 8. Repository and implementation boundaries

1.  Keep Tool Bridge implementation inside its existing module boundary.
2.  Keep Build Branch implementation inside its existing module
    boundary.
3.  Do not create a second relay execution core.
4.  Do not place GitHub calls inside route adapters.
5.  Do not place GitHub credentials in agent-facing adapters.
6.  Do not make Build Branch depend on Tool Bridge internals or vice
    versa.
7.  Shared code must be limited to deterministic contracts/primitives
    with clear ownership.
8.  Preserve existing working code where it satisfies the new contracts;
    replace only where required.
9.  All changes must include tests and documentation updates.
10. Do not silently alter unrelated module behaviour.

## 9. Security and data handling rules

-   Default deny for paths, file types, operations and unknown states.
-   Canonicalize before authorizing or hashing.
-   Never follow symlinks or execute untrusted repository content during
    inspection.
-   Reject submodules and unsupported Git objects.
-   Treat truncated API responses and incomplete reads as failures.
-   Bind approvals to immutable content and policy identity.
-   Keep credentials out of logs, URLs where avoidable, clipboard
    results and audit payloads.
-   Rotate and revoke keys/tokens through documented operator controls.
-   Fail closed on GitHub, Cloudflare, storage, signing and
    state-machine failures.
-   Keep the target repository outside the agent's credential boundary.
-   Never merge automatically.

## 10. Documentation requirements

Each phase must update the documentation it changes. At minimum,
maintain:

-   module architecture and responsibility boundaries;
-   agent capability classes and adapter matrix;
-   contract and protocol specifications;
-   session and approval lifecycle;
-   GitHub App and Cloudflare secret custody;
-   policy and quota definitions;
-   operator procedures;
-   agent handoff instructions;
-   build/test commands;
-   threat model and residual risks;
-   POC and release evidence.

## 11. Definition of programme completion

The remediation programme is complete only when:

-   both modules have one authoritative execution core each;
-   all six adapters feed their respective core;
-   the two modules preserve their distinct approval semantics;
-   all route-parity tests pass;
-   Class A is protected by enforceable repository/ref controls;
-   Class B's GET-write exception is either explicitly accepted with
    controls or withheld from production;
-   all content is validated, approved, applied and read back through
    the core;
-   the operator remains the sole acceptance/merge authority;
-   all evidence and documentation are complete.

------------------------------------------------------------------------

# Part V --- External technical references

These references were checked while reviewing the engineering note. They
support technical verification; they do not replace the Phase 0
account-specific tests.

1.  [GitHub --- Generating an installation access
    token](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/generating-an-installation-access-token-for-a-github-app):
    one-hour token expiry, repository ID scoping and permission
    narrowing.
2.  [GitHub --- Obtaining a JSON Web Token for a GitHub
    App](https://docs.github.com/en/apps/creating-github-apps/authenticating-with-a-github-app/obtaining-a-json-web-token-jwt-for-a-github-app):
    RS256, `iat`, `exp` and `iss` requirements.
3.  [GitHub --- About
    rulesets](https://docs.github.com/en/repositories/configuring-branches-and-merges-in-your-repository/managing-rulesets/about-rulesets):
    plan availability for repository rulesets and push rulesets.
4.  [GitHub --- Choosing permissions for a GitHub
    App](https://docs.github.com/en/apps/creating-github-apps/registering-a-github-app/choosing-permissions-for-a-github-app):
    least-privilege permission selection and repository creation
    permission.
5.  [GitHub Changelog --- GitHub App least-privilege
    improvements](https://github.blog/changelog/2026-10-13-github-app-improvements-for-least-privilege-and-management/):
    `repository_creation:write` and installation repository management.
6.  [Cloudflare --- Workers
    limits](https://developers.cloudflare.com/workers/platform/limits/):
    CPU, request and plan limits.
7.  [RFC 9110 --- HTTP
    Semantics](https://www.rfc-editor.org/rfc/rfc9110.html): safe-method
    semantics and GET behaviour.

------------------------------------------------------------------------

**End of implementation programme.**
