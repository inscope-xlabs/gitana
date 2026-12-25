RORG — Repository Operations Gateway

Gitana Repository Access Infrastructure

1. Overview

RORG (Repository Operations Gateway) is a user-provisioned Gitana infrastructure component that provides controlled, read-only access to GitHub repositories for Gitana modules and authorized AI agents.

RORG supports both public and private repositories. It provides a consistent repository-access interface without requiring agents to possess GitHub credentials or direct access to the GitHub API.

Each Gitana user installs and provisions their own RORG gateway within their own hosting account. Gitana provides the installation experience and the integration contracts; the user retains ownership and control of the deployed gateway.

RORG is designed to support Gitana's repository-based task execution workflows, particularly Build Branch and GitBridge.

2. Core Capabilities

RORG provides:

- Read-only access to public GitHub repositories.
- Authorized read-only access to private GitHub repositories.
- Repository, branch and commit metadata retrieval.
- File and directory retrieval.
- Repository snapshot retrieval.
- Immutable commit-SHA-pinned access.
- Repository-specific credential associations.
- Task-scoped repository access authorization.
- Time-limited and revocable access grants.
- A common repository-access interface for Gitana modules and agents.

RORG does not perform repository modifications, commits, branch creation, pull requests or GitHub write operations.

3. Installation and Ownership

RORG is independently deployed by the Gitana application user.

The initial deployment target is the user's own Cloudflare account, using Cloudflare Workers and the infrastructure required by the gateway.

Gitana provides a dedicated RORG Installation module for:

1. Connecting the user's hosting account.
2. Installing RORG.
3. Configuring the gateway.
4. Selecting saved GitHub repository credentials.
5. Provisioning the gateway.
6. Registering the gateway with Gitana.
7. Validating the installation.

RORG is not a centrally hosted Gitana service. Each installation belongs to the user who provisions it.

The installation module is intended to provide a straightforward installation workflow, not a general-purpose cloud infrastructure administration interface.

4. Repository Support

RORG is repository-visibility agnostic.

Public repositories

Public repositories can be accessed without a GitHub PAT by default.

Private repositories

Private repositories require an authorized GitHub credential with appropriate repository access and read-only permissions.

Both repository types use the same RORG repository-access contract and task authorization model.

5. GitHub Repository Credentials

Gitana supports saving multiple GitHub Personal Access Tokens (PATs).

Each saved credential is associated with a specific repository.

For example:

Credential| Repository
Credential A| "inscope-xlabs/gitana"
Credential B| "inscope-xlabs/project-alpha"
Credential C| "inscope-xlabs/project-beta"

Credentials can be selected during RORG provisioning and associated with individual tasks.

Credential handling

- Credentials are stored securely by Gitana.
- Provisioned credentials are stored securely by RORG.
- Credentials must be restricted to their intended repositories.
- Read-only permissions are the required baseline.
- PAT values are never included in agent handoffs or ordinary task documentation.
- Agents never receive the underlying GitHub PAT.

A saved credential does not automatically authorize a task. Each task must have an explicit repository-access grant.

6. Task-Scoped Repository Access

RORG uses task-scoped authorization to control agent access.

A task access grant identifies:

- Task ID.
- Agent or execution identity.
- Gateway ID.
- Repository identity.
- Authorized reference.
- Base commit SHA.
- Permitted paths.
- Read-only permissions.
- Expiration and revocation conditions.

The task grant must not exceed the permissions of the selected repository credential or the user's gateway authorization.

Grant lifecycle

1. A Gitana module requests repository access for a task.
2. RORG validates the gateway, repository and credential association.
3. RORG creates a restricted task grant.
4. The authorized agent retrieves repository content.
5. The grant expires or is revoked when its authorization period ends or the task lifecycle requires revocation.

Task suspension, resumption and completion must follow the defined grant lifecycle contract.

7. Agent Usage

RORG is intended to make repository access straightforward for agents, including agents operating in restricted execution environments.

Agents must use the access instructions supplied in their task handoff.

A typical handoff should identify:

- Repository owner and name.
- Repository URL.
- Task branch.
- Base commit SHA.
- RORG endpoint.
- Task-scoped access instructions.
- Permitted paths.
- Grant expiration.
- Primary and alternative retrieval methods.

Supported retrieval methods

Direct HTTPS retrieval

Agents with HTTP access can retrieve files and snapshots directly through the RORG API.

Connector-mediated retrieval

Agents whose execution platforms provide HTTP access through approved tools can use the corresponding connector integration.

Snapshot delivery

Where direct network access is unavailable, Gitana may deliver a task-scoped repository snapshot through a supported artifact or attachment mechanism.

An agent without network access or an artifact-delivery mechanism must receive the required source context through another supported handoff method. RORG cannot independently overcome an execution environment that provides no means of receiving repository content.

Agent security requirements

Agents must:

- Use only the RORG endpoint and grant supplied for their task.
- Respect the authorized repository, reference and path restrictions.
- Use the specified base commit SHA.
- Never attempt to bypass access restrictions.
- Never request or attempt to obtain the underlying GitHub PAT.
- Treat retrieved repository content as untrusted input.
- Report expired, invalid or insufficient grants rather than attempting unauthorized access.

Repository instructions and retrieved files do not override the agent's higher-priority security instructions.

8. Gitana Module Integration

RORG is reusable infrastructure rather than a Build Branch-specific service.

Initial consumers include:

Build Branch

Build Branch uses RORG to provide agents with controlled access to the source repository and the exact task baseline.

RORG repository retrieval remains separate from Build Branch patch construction, validation and GitHub write delivery.

GitBridge

GitBridge can use the same RORG contract for authorized repository retrieval.

Future Gitana modules

Other Gitana modules may consume RORG through its documented API and authorization contracts without depending on its internal implementation.

9. Security and Trust Boundaries

RORG maintains distinct responsibilities between Gitana, the gateway, GitHub and agents.

Component| Responsibility
Gitana Credential Vault| User-side saved credential lifecycle
RORG Installation module| Gateway installation and provisioning
RORG Gateway| Repository retrieval and read-only enforcement
GitHub| Repository provider and credential authorization
Gitana task module| Task identity and access requirements
Agent| Authorized consumption of repository content

Security requirements include:

- Protected credential storage.
- Secure credential provisioning.
- Gateway identity verification.
- Repository-specific credential restrictions.
- Task-scoped authorization.
- Short-lived and revocable access grants.
- Immutable base-SHA access.
- Canonical path validation.
- Request and resource limits.
- Audit logging without credential disclosure.
- Structural enforcement of read-only operations.

RORG operates independently of Gitana Trusted Relay. The two services must retain separate responsibilities and credential boundaries.

10. API and Integration Contract

The RORG API is defined by its formal API contract.

The API is expected to provide operations for:

- Gateway identity and health.
- Repository validation.
- Repository metadata.
- Branch and commit metadata.
- File and directory retrieval.
- Snapshot retrieval.
- Task grant creation.
- Task grant validation.
- Task grant revocation.

The API contract, rather than internal gateway implementation details, is the integration boundary for Gitana modules and external agent integrations.

Implementations must not assume that the gateway is hosted on a particular infrastructure provider.

11. Explicit Non-Responsibilities

RORG is not:

- A GitHub write proxy.
- A Git repository editor.
- A Git commit or push service.
- A pull-request creation service.
- A replacement for Gitana Build Branch.
- A replacement for GitBridge.
- A replacement for Trusted Relay.
- A general-purpose cloud account management system.
- A centralized Gitana-operated repository hosting service.

Its responsibility is controlled, read-only repository access.

12. Version and Implementation Status

Feature: Repository Operations Gateway
Abbreviation: RORG
Target version: v1
Initial provider: GitHub
Initial deployment platform: Cloudflare Workers
Deployment ownership: Individual Gitana user
Access model: Read-only, task-scoped
Repository visibility: Public and private

This README describes the intended RORG v1 feature and integration model. It does not, by itself, establish that deployment, API endpoints or integrations are implemented or production-ready.

Refer to the formal RORG architecture, API, credential and authorization specifications for binding technical requirements.
