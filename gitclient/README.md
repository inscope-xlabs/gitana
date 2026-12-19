# `:gitclient`

Typed **git client** port for Gitana, separate from the RTB bridge tool surface.

The bridge **must not** clone, checkout, or maintain a working tree (RTB-06). This module is the place for multi-file publishes and optional local Git.

## Backends

| Class | Mechanism | Working tree |
| --- | --- | --- |
| `GitHubGitDataClient` | GitHub Git Data API (blobs → tree → commit → ref) | None |
| `JGitLocalGitClient` | Eclipse JGit under a directory you provide | Yes (local only) |

## Port

```kotlin
interface GitClientPort {
    suspend fun createBranch(request: CreateBranchRequest): CreateBranchResult
    suspend fun publishTree(request: PublishTreeRequest): PublishTreeResult
}
```

- `CommitBase.EMPTY` — orphan-style commit (no parents); good for `assets/launcher-icons`.
- `CommitBase.FROM_REF` — parent is an existing branch/tag/SHA.

## Example (launcher icons on an orphan branch via GitHub)

```kotlin
val client = GitHubGitDataClient(UrlConnectionGitHubTransport { token })
client.publishTree(
    PublishTreeRequest(
        repository = "owner/repo",
        branch = "assets/launcher-icons",
        message = "Launcher icons",
        files = listOf(
            StagedFile("play_store_512.png", bytes512),
            StagedFile("1024.png", bytes1024),
            // … res/** entries
        ),
        base = CommitBase.EMPTY,
    ),
)
```

## Wiring

Not wired into `:app` yet. Compose a backend in the host graph when a product flow needs it; do not route free-form shell through RTB.
