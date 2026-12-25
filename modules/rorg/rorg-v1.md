### RORG Implementation Plan

Repository Operations Gateway — Gitana

AUTHORISED DOCUMENT CORRECTION AND CHANGE CONTROL

Mandatory instruction for all authorised AI agents, developers and contributors modifying this document.

This document is a controlled project artefact. Its contents, requirements, decisions, implementation instructions and defined scope must be preserved unless a correction is necessary under the authority granted below.

1. Authorised Direct Corrections

An authorised agent is permitted and required to correct the following defects directly within this document when discovered:

- Critical technical deficiencies that would materially compromise implementation, security, reliability or architectural integrity.
- Security vulnerabilities, unsafe instructions or insecure implementation requirements.
- Incorrect, contradictory or technically invalid statements.
- Internal inconsistencies, including conflicting requirements, dependencies, terminology or acceptance criteria.
- Syntax, formatting or structural errors that make instructions ambiguous, invalid or materially difficult to interpret.
- Missing essential clarification where its absence would result in an unsafe, incorrect or materially defective implementation.

Corrections must be limited to what is necessary to resolve the identified defect. The agent must preserve the original intent, scope and authority of the document wherever possible.

2. Mandatory Version and Change-Date Updates

Whenever an authorised direct correction is made:

1. Update the document's version code in accordance with its existing versioning convention. If no convention exists, increment the patch version.
2. Record the date of the correction using ISO 8601 format ("YYYY-MM-DD").
3. Update the document's change history or revision record, if present.
4. Identify the correction sufficiently to establish what was changed and why.

The version and date must reflect the actual document modification, not the date on which the defect was first discovered.

3. Changes Prohibited Within This Document

All changes other than the authorised corrections described in Section 1 MUST NOT be made directly to this document.

This prohibition includes:

- New features, capabilities or requirements.
- Enhancements, optimisations or refactoring proposals.
- Changes to approved architectural decisions.
- Changes to implementation scope or sequencing.
- New acceptance criteria or implementation stages.
- Alternative designs or recommendations.
- Completion records, progress updates or implementation findings.
- Decisions requiring operator approval.
- Clarifications that do not resolve an existing material defect.

Such matters must be recorded in the appropriate separate, external project register or artefact, as applicable, including:

- Completion Register.
- Decision Register.
- Addendum Register.
- Issue or Defect Register.
- Change Request Register.
- Risk Register.
- Other explicitly designated project records.

Where a suitable register does not exist, the agent must report the requirement for one rather than silently modifying this document.

4. Preservation of Document Authority

The agent MUST NOT use the correction authority to introduce personal preferences, redesign approved solutions, expand scope or reinterpret requirements.

Where a defect cannot be corrected without making a substantive architectural, functional or scope decision, the agent must:

1. Preserve the existing document provisionally.
2. Record the identified defect and its implications in the appropriate external register.
3. Clearly identify the decision or approval required.
4. Avoid implementing an unapproved alternative.

Corrections must not silently weaken security requirements, remove safeguards, relax acceptance criteria or introduce new implementation obligations beyond what is strictly necessary to resolve the defect.

5. Mandatory Reporting

At the conclusion of its work, the agent must provide a concise report identifying:

- Whether direct corrections were made.
- The defects corrected and their locations.
- The previous and updated document version codes, where applicable.
- The correction date.
- Any issues, decisions, enhancements or proposed changes recorded externally.
- Any unresolved critical deficiencies requiring operator attention.

If no direct correction was necessary, the document's version and revision date must remain unchanged.

6. Governing Rule

This document may be modified directly only to correct an existing material defect within the explicitly authorised categories above. Every other alteration must be recorded separately and must not be incorporated into this document without explicit approval through the applicable change-control process.

When uncertain whether a proposed modification qualifies as an authorised correction, the agent MUST NOT modify the document directly. It must record the matter externally and seek operator direction.

### 1\. Purpose

Implement RORG as a user-provisioned, independently deployed Gitana infrastructure component that provides controlled, read-only access to GitHub repositories.

The implementation includes:

* A dedicated RORG Installation module in the Gitana Android application.

* Support for installing and provisioning RORG in the Gitana user's own hosting account.

* A facility for saving multiple repository-specific GitHub Personal Access Tokens (PATs).

* The ability to associate saved credentials with a gateway during provisioning and with individual Build Branch tasks.

* A repository-visibility-agnostic access contract supporting both public and private repositories.

* Secure, task-scoped repository access for authorized agents and Gitana modules.

RORG is not a repository editor, GitHub write proxy, general infrastructure-management dashboard, or replacement for the existing Trusted Relay.

### 2\. Architectural decisions and boundaries

The following decisions establish the implementation baseline.

| Area                   | Decision                                                       |
| ---------------------- | -------------------------------------------------------------- |
| Product identity       | Repository Operations Gateway (RORG)                           |
| Deployment ownership   | Each Gitana user provisions their own instance                 |
| Initial hosting target | Cloudflare Workers                                             |
| Repository visibility  | Public and private                                             |
| Repository provider    | GitHub initially                                               |
| Access model           | Read-only                                                      |
| Authorization          | Task-scoped grants                                             |
| Credentials            | Multiple saved, repository-specific PATs                       |
| Credential selection   | Gateway-level and task-level associations                      |
| Android interface      | Dedicated RORG Installation module                             |
| Gateway management     | Limited to installation, provisioning and essential validation |
| Trusted Relay          | Separate infrastructure and trust boundary                     |
| Consumers              | Build Branch, GitBridge and future Gitana modules              |

### Important credential distinction

A saved PAT is a provider credential, not an agent credential.

The intended flow is:

* The user saves a PAT in Gitana and associates it with a repository.

* During gateway provisioning, the user selects which saved credentials should be made available to RORG.

* When a task requires repository access, the task identifies its repository and selects or inherits an authorized credential association.

* RORG validates the requested access and issues a narrowly scoped task grant.

* The agent accesses repository content through RORG, never receiving the underlying PAT.

A gateway-level credential association makes a credential available to the gateway; it does not automatically authorize every task to use it.

For public repositories, RORG should use unauthenticated GitHub access unless authentication is explicitly needed for a supported operational reason.

### 3\. Implementation phases

The implementation is divided into nine phases. Each phase is a self-contained implementation task with its own scope, deliverables and acceptance criteria.

* Phase 1 — Architecture and Contract Definition

    Establish the technical foundations and interfaces before implementation.

* Phase 2 — GitHub Credential Vault

    Implement secure storage and management of multiple repository-specific PATs.

* Phase 3 — RORG Gateway Core

    Implement the independently deployable, read-only repository access service.

* Phase 4 — RORG Installation Module

    Implement the dedicated Android installation and provisioning experience.

* Phase 5 — Credential Provisioning and Gateway Registration

    Connect saved credentials to the deployed gateway and establish its trusted identity.

* Phase 6 — Task-Scoped Authorization

    Implement task grants, credential selection, restrictions and revocation.

* Phase 7 — Build Branch and GitBridge Integration

    Make RORG usable by existing Gitana modules through the common contract.

* Phase 8 — Agent Access and Delivery Mechanisms

    Support repository retrieval by agents with different network and execution capabilities.

* Phase 9 — Security, Integration and Release Validation

    Verify the complete system and establish release readiness.

### Phase 1 — Architecture and Contract Definition

Objective: Establish a stable, implementation-independent contract for RORG and its relationship with Gitana.

Implementation tasks

* Define RORG's responsibilities and explicit non-responsibilities.

* Define the RORG Gateway API, including:

    * Gateway identity and health.

    * Repository identification and validation.

    * Branch and commit metadata.

    * File and directory retrieval.

    * Repository snapshots.

    * Task grant creation, validation and revocation.

* Define canonical repository identity, including provider, owner and repository name.

* Define immutable commit-SHA pinning and branch-reference resolution.

* Define the credential model:

    * Credential ID.

    * Repository association.

    * Provider identity.

    * Permission scope.

    * Credential status and expiry.

* Define gateway and task association semantics.

* Define the installation and provisioning contract.

* Define authentication between Gitana and RORG.

* Define error responses, rate limits, pagination and payload limits.

* Document trust boundaries between Gitana, RORG, GitHub and agents.

Deliverables

* RORG Architecture Specification v1.

* RORG API Contract v1.

* RORG Credential and Authorization Model v1.

* RORG Installation and Provisioning Contract v1.

* Threat Model and Trust Boundary Specification.

Acceptance criteria

* All consuming modules can use the same documented repository-access contract.

* No interface assumes that a repository is private.

* The contract cannot authorize repository write operations.

* Credential ownership and task authorization are unambiguously separated.

* The architecture does not depend on Trusted Relay.

### Phase 2 — GitHub Credential Vault

Objective: Allow the Gitana user to save and reuse multiple GitHub PATs, each associated with a specific repository.

Implementation tasks

* Implement a credential record model.

* Implement secure PAT entry and validation.

* Support multiple credentials for different repositories.

* Support multiple credentials for the same repository, allowing replacement or rotation without losing the existing record.

* Validate the token against GitHub and verify its repository access.

* Validate the required read-only permissions.

* Associate credentials with canonical repository identities.

* Implement credential selection, replacement, revocation and deletion.

* Maintain non-sensitive metadata:

    * Credential display name.

    * Repository association.

    * GitHub account identifier.

    * Creation date.

    * Last validation date.

    * Expiry information, when available.

    * Credential status.

* Implement secure storage and retrieval.

Security requirements

* Encrypt credentials at rest using platform-appropriate protected storage.

* On Android, protect local encryption keys using Android Keystore.

* Never display complete PAT values after initial entry.

* Never place PAT values in logs, task descriptions, handoffs or agent-visible files.

* Do not use ordinary preferences or unencrypted database fields for PAT storage.

* Ensure credential replacement and revocation have defined effects on associated gateway credentials and active grants.

Important implementation decision: Android Keystore protects locally stored credentials, but does not automatically secure their transfer to RORG. The provisioning contract must define a secure, authenticated transfer mechanism. The gateway must store transferred PATs encrypted at rest, with encryption keys protected separately from the credential records. Cloudflare KV must not be treated as a secret vault.

Deliverables

* GitHub Credential Vault component.

* Credential data model and repository association.

* PAT validation service.

* Secure storage implementation.

* Credential lifecycle tests.

Acceptance criteria

* Users can save and retrieve multiple repository-specific credential records.

* A credential cannot be accidentally associated with a different repository.

* Invalid, insufficiently scoped or revoked credentials are rejected or marked appropriately.

* Credential values are never exposed through ordinary application or gateway interfaces.

### Phase 3 — RORG Gateway Core

Objective: Implement the actual repository access service as an independently deployable component.

Implementation tasks

* Create the RORG gateway codebase and deployment structure.

* Implement the gateway API defined in Phase 1.

* Implement GitHub public repository access without requiring a PAT.

* Implement authenticated access to private repositories.

* Implement repository identity and permission validation.

* Implement branch and commit metadata retrieval.

* Implement file and directory retrieval.

* Implement repository snapshot generation.

* Pin task access to an exact base commit SHA.

* Implement path restrictions and canonical path validation.

* Enforce read-only operations at the gateway boundary.

* Implement bounded request sizes, pagination, rate limiting and timeout handling.

* Implement structured audit events without recording credentials or sensitive content unnecessarily.

Deployment requirements

* Initially support Cloudflare Workers.

* Keep hosting-specific code behind a deployment adapter where practical.

* Keep the gateway API independent of Cloudflare-specific implementation details.

* Isolate user deployments from each other.

* Do not depend on a centrally hosted Gitana gateway.

Deliverables

* RORG Gateway v1.

* GitHub repository provider adapter.

* Cloudflare deployment package.

* Gateway configuration specification.

* Automated API and security tests.

Acceptance criteria

* The gateway can retrieve public and authorized private repository content.

* It can retrieve content at a specified commit SHA.

* It rejects write, delete and mutation requests.

* It cannot access a repository outside the authorization available to its deployment.

* It functions independently of the Android application after provisioning.

### Phase 4 — RORG Installation Module

Objective: Provide the dedicated Gitana Android module through which users install and provision their own RORG gateway.

This is an installation-focused module, not a comprehensive gateway-management subsystem.

Implementation tasks

* Create a first-class RORG Installation module.

* Implement the initial installation screen.

* Implement hosting-provider account connection.

* Implement account and deployment prerequisites validation.

* Implement installation configuration.

* Implement deployment initiation.

* Implement deployment progress and error reporting.

* Implement initial gateway registration.

* Implement installation verification.

* Provide a clear completion result containing the gateway identity and endpoint.

Installation experience

The user should be able to:

* Connect their own Cloudflare account.

* Install RORG into that account.

* Select the GitHub credentials to provision.

* Configure the initial gateway.

* Complete gateway registration with Gitana.

* Verify that the installation works.

The module should not require the user to manually copy source code, create infrastructure resources by hand or edit deployment files.

Deliverables

* RORG Installation Android module.

* Hosting account connection flow.

* Deployment orchestration.

* Installation configuration model.

* Installation status and validation screens.

Acceptance criteria

* A user can install RORG into their own account through the Gitana application.

* The deployment is demonstrably owned by that account.

* Installation failures are reported clearly and can be retried safely.

* The installation process does not expose hosting or GitHub credentials to agents.

### Phase 5 — Credential Provisioning and Gateway Registration

Objective: Connect the Credential Vault to the independently deployed RORG instance.

Implementation tasks

* Implement secure Gitana-to-gateway provisioning authentication.

* Implement credential selection during installation.

* Allow multiple saved PATs to be provisioned to the same gateway.

* Transfer credentials securely without exposing them in task artifacts.

* Store gateway-side credentials encrypted.

* Associate each provisioned credential with its canonical repository identity.

* Implement gateway registration and unique gateway identification.

* Implement gateway ownership verification.

* Validate each provisioned credential against its intended repository.

* Support credential updates, replacement and revocation.

* Prevent credentials from being silently reassigned to unrelated repositories.

Deliverables

* Gateway credential provisioning API.

* Secure credential transfer implementation.

* Gateway registration protocol.

* Credential-to-gateway association model.

* Provisioning validation tests.

Acceptance criteria

* A gateway can hold multiple repository-specific credentials.

* Credentials remain isolated by repository association.

* Gitana can verify that the gateway belongs to the expected user account.

* Credential provisioning is repeatable without creating duplicate or conflicting associations.

* No underlying PAT is returned to an agent or exposed through the gateway's normal repository API.

### Phase 6 — Task-Scoped Authorization

Objective: Allow Gitana modules to grant an agent narrowly scoped repository access through RORG.

Implementation tasks

* Define the task authorization request.

* Implement task-to-repository association.

* Implement gateway selection for tasks where multiple gateways are registered.

* Implement credential selection:

    * Explicit task selection.

    * Inheritance from an eligible gateway association.

    * No automatic credential selection where ambiguity exists.

* Implement task-specific grants.

* Bind grants to:

    * Task ID.

    * Agent or execution identity.

    * Gateway ID.

    * Repository ID.

    * Authorized reference and base SHA.

    * Permitted path scope.

    * Read-only permissions.

    * Expiration.

* Implement grant validation on every protected request.

* Implement grant expiration and revocation.

* Define suspension and resumption behaviour.

* Implement audit records for grant creation and use.

Critical rule: A task grant must never be broader than the combination of the user's gateway authorization, the selected repository credential's permissions and the task's explicit access requirements.

For public repositories, the same grant model applies even though no PAT is needed.

Deliverables

* Task Authorization Service.

* Task Grant API.

* Credential selection and inheritance logic.

* Grant lifecycle implementation.

* Authorization test suite.

Acceptance criteria

* Agents cannot access repositories simply because a gateway has credentials for them.

* A task cannot access another task's grant.

* A grant cannot exceed its repository, reference, path or time restrictions.

* Revoked and expired grants are rejected.

* Task suspension and completion have predictable authorization consequences.

### Phase 7 — Build Branch and GitBridge Integration

Objective: Integrate RORG into the existing Gitana modules without making either module dependent on RORG-specific internal implementation details.

Implementation tasks

* Implement a common Gitana repository-access client.

* Implement gateway discovery and selection.

* Implement task repository-access configuration.

* Extend Build Branch task creation to support:

    * Repository selection.

    * Repository reference and base SHA.

    * Gateway selection.

    * Saved credential selection where required.

    * Path restrictions.

* Implement Build Branch task-to-RORG grant creation.

* Include the resulting access instructions in the agent handoff.

* Implement GitBridge integration through the same repository-access contract.

* Ensure both modules handle unavailable gateways, invalid grants and expired credentials.

* Preserve existing GitHub write and patch-delivery responsibilities outside RORG.

Handoff requirements

The agent handoff should include:

* Repository identity.

* Task branch and base commit SHA.

* RORG endpoint.

* Authorized access instructions.

* Permitted paths.

* Grant expiration information.

* Primary and alternative retrieval methods.

* Relevant repository URLs.

It must not include the underlying GitHub PAT.

Deliverables

* Shared Gitana RORG client.

* Build Branch integration.

* GitBridge integration.

* Updated task and handoff models.

* Integration tests.

Acceptance criteria

* Build Branch can authorize a task and provide usable repository access instructions.

* GitBridge can use the same RORG API.

* Neither module requires knowledge of RORG's internal credential storage.

* Existing patch-based delivery and GitHub write mechanisms remain independent.

* Tasks without RORG access continue to work through their existing supported mechanisms.

### Phase 8 — Agent Access and Delivery Mechanisms

Objective: Make RORG usable by agents with different execution environments, including restricted Class C agents.

This phase is particularly important because an HTTPS endpoint alone does not guarantee that every agent can access it.

Implementation tasks

* Implement direct HTTPS retrieval for agents with HTTP access.

* Provide a simple documented retrieval interface.

* Support individual file retrieval.

* Support repository snapshot retrieval.

* Define snapshot packaging, integrity verification and size limits.

* Provide an alternative connector-mediated retrieval mechanism for environments without direct HTTP access.

* Support delivery of retrieved artifacts through an appropriate Gitana-supported attachment or handoff mechanism.

* Define behaviour when an agent has no outbound network access.

* Ensure every access method enforces the same task grant.

* Ensure all returned repository content is treated as untrusted input.

Supported access patterns

| Agent capability                             | Access method                                                        |
| -------------------------------------------- | -------------------------------------------------------------------- |
| HTTPS client available                       | Direct RORG API                                                      |
| HTTP available through platform tools        | Connector-mediated retrieval                                         |
| No direct network, but attachments supported | Task-scoped snapshot delivery                                        |
| No network and no artifact delivery          | Preloaded task context or an explicitly unsupported access condition |

Important security requirement: A bearer token is still a credential, even if it is short-lived. If direct access requires one, it must be task-scoped, short-lived, revocable and delivered through an appropriate protected channel. Do not place it in a publicly readable task README or ordinary handoff text.

Deliverables

* Agent Access Guide.

* Direct HTTPS retrieval interface.

* Connector-mediated access contract.

* Snapshot delivery implementation.

* Restricted-agent compatibility tests.

Acceptance criteria

* Agents with direct HTTP access can retrieve authorized content.

* Agents without direct network access have a supported alternative where their platform permits artifact delivery.

* All retrieval methods enforce equivalent authorization restrictions.

* No agent receives an underlying GitHub PAT.

* The system clearly identifies environments for which no viable retrieval mechanism exists.

### Phase 9 — Security, Integration and Release Validation

Objective: Establish that the complete RORG implementation is secure, reliable and ready for production deployment.

Implementation tasks

* Perform a full API security assessment.

* Test credential encryption and transfer.

* Test gateway ownership and registration.

* Test cross-user and cross-task isolation.

* Test repository and path restrictions.

* Test read-only enforcement, including attempts to bypass API restrictions.

* Test expired, revoked and insufficiently privileged PATs.

* Test public and private repository access.

* Test immutable base-SHA retrieval.

* Test grant expiry, suspension and revocation.

* Test snapshot integrity and resource limits.

* Test gateway deployment failure and recovery.

* Test Build Branch and GitBridge integration.

* Test restricted Class C agent workflows.

* Test credential rotation and gateway redeployment.

* Complete documentation and operational readiness review.

Deliverables

* RORG Security Assessment.

* End-to-End Integration Test Report.

* Deployment and Installation Guide.

* Agent Access Guide.

* RORG v1 Release Readiness Report.

Acceptance criteria

* All critical security tests pass.

* No repository write operation can be performed through RORG.

* No cross-user or cross-task access is possible.

* Credential revocation and task grant revocation behave as specified.

* Installation and provisioning can be repeated reliably.

* Build Branch and GitBridge both pass their RORG integration tests.

* Production release blockers are resolved or explicitly documented and accepted.

### 4\. Implementation dependency map

The phases should follow this dependency order:

```text
        Phase 1 — Architecture and Contracts
                          |
              +-----------+-----------+
              |                       |
           Phase 2                 Phase 3
      Credential Vault          Gateway Core
              |                       |
              +-----------+-----------+
                          |
           Phase 4 — Installation Module
                          |
     Phase 5 — Credential Provisioning and Registration
                          |
            Phase 6 — Task Authorization
                          |
              +-----------+-----------+
              |                       |
           Phase 7                 Phase 8
     Gitana Integration          Agent Access
              |                       |
              +-----------+-----------+
                          |
            Phase 9 — Release Validation
```

Phases 2 and 3 can proceed in parallel after Phase 1. Phases 7 and 8 can also proceed in parallel once the authorization contract and its implementation are sufficiently stable.

### 5\. Critical design decisions to settle before implementation

There are several decisions that should be explicitly resolved in Phase 1 rather than left to individual implementation agents.

| Decision                 | Recommended baseline                                                               |
| ------------------------ | ---------------------------------------------------------------------------------- |
| GitHub authentication    | Fine-grained PATs, read-only permissions                                           |
| PAT storage in Android   | Encrypted storage with Android Keystore                                            |
| PAT storage in RORG      | Encrypted server-side credential store                                             |
| Gateway hosting          | User-owned Cloudflare account                                                      |
| Gateway registration     | Unique gateway identity and authenticated registration                             |
| Task authorization       | Short-lived, revocable task grants                                                 |
| Repository version       | Exact commit SHA                                                                   |
| Public repository access | Anonymous GitHub access by default                                                 |
| Snapshot delivery        | Supported alongside individual file retrieval                                      |
| Agent authentication     | Protected delivery of task-scoped credentials or connector-mediated authentication |
| Multiple gateways        | Explicit gateway selection for each task where necessary                           |

One additional recommendation: Do not make the installation module responsible for the permanent storage of gateway credentials. Its role is to collect the user's provisioning choices and securely transfer the selected credentials to the gateway. The Credential Vault should own their Gitana-side lifecycle; RORG should own the gateway-side credential material.

### 6\. Recommended implementation milestones

For practical delivery, I would group the phases into four milestones.

| Milestone                 | Included phases | Outcome                                               |
| ------------------------- | --------------- | ----------------------------------------------------- |
| M1 — Foundation           | 1–3             | Contract, credential vault and working gateway        |
| M2 — Installation         | 4–5             | User can install, provision and register RORG         |
| M3 — Integration          | 6–8             | Tasks and agents can use authorized repository access |
| M4 — Production readiness | 9               | Validated, releasable implementation                  |

### Production release gates

I recommend three mandatory gates:

* Gate A — Deployment readiness: RORG can be installed and provisioned independently in a user's account, with credentials transferred securely.

* Gate B — Functional readiness: Public and private repository access, task authorization, Build Branch and GitBridge integration all work end to end.

* Gate C — Security readiness: Read-only enforcement, credential isolation, task isolation and revocation have passed security testing.

A successful deployment alone must not be considered evidence of production readiness.

### 7\. Scope exclusions for RORG v1

To prevent scope expansion, the following should remain outside this implementation:

* Repository write operations or GitHub push functionality.

* A general-purpose Cloudflare account administration module.

* A general-purpose gateway monitoring and analytics dashboard.

* A replacement for Trusted Relay.

* A general agent-management subsystem.

* Non-GitHub repository providers.

* Automatic repository modification or branch creation.

* A centralized Gitana-operated gateway hosting service.

These can be considered separately in future versions.

### 8\. Final implementation recommendation

I recommend treating the nine phases as nine independently executable implementation tasks, with Phase 1 establishing the binding contracts for all subsequent work.

There is one particularly important architectural consideration: RORG must be useful even when the agent has no GitHub credentials, no GitHub account and restricted network access. Its value is not simply proxying GitHub requests; it is providing a consistent, controlled repository-access capability to Gitana's different execution environments.

The resulting system has three cleanly separated layers:

* Gitana application: Credential Vault, RORG Installation and task integration.

* User-owned RORG infrastructure: Provider authentication, repository retrieval, authorization and read-only enforcement.

* Agent execution environment: Receives only the repository content and narrowly scoped access needed to execute its task.

This is the implementation direction I recommend for RORG v1.

### Document version and revision history

**Version:** 1.0.0 · **Revision date:** 2026-12-25

| Version | Date | Change | Reason |
|---|---|---|---|
| 1.0.0 | 2026-12-25 | Restored the layout of the §4 dependency map. | The map read as a flat list (RIR-012). No requirement changed. |
