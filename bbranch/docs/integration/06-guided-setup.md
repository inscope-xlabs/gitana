# Integration guide — stage 6 (guided task setup)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage adds the **guided setup**: the five step wizard that sets a task up, the drafts
that survive the closing of the app, the templates and the review step that publishes the
contract.

The integration of stage 4 still applies. This document repeats it, so that it can be
applied on its own, and it marks the two edits that are new.

---

## 1. Register the module in the Gradle build

### `settings.gradle.kts`

```kotlin
include(":bbranch")
```

### `app/build.gradle.kts`

```kotlin
dependencies {
  implementation(project(":bbranch"))
  // ...
}
```

**Unchanged against stage 4.**

---

## 2. Build the screen in the host application

### 2.1 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/BridgeApplication.kt`

**Unchanged against stage 4.** The graph already carries the stores of the wizard:

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }

    val buildBranchGraph: BuildBranchGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BuildBranchGraph(context = applicationContext)
    }
}
```

### 2.2 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

**Unchanged against stage 4:**

```kotlin
import androidx.lifecycle.createSavedStateHandle
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen

// inside onCreate:
val buildBranchGraph = (application as? BridgeApplication)?.buildBranchGraph

// inside setContent:
if (buildBranchGraph != null) {
    BuildBranchScreen(
        viewModel = buildBranchGraph.buildViewModel(createSavedStateHandle()),
    )
}
```

### 2.3 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt`

**This is the file that changes in this stage.** The wizard is a screen of its own, so it
needs a destination of its own, and the Build Branch screen needs to know how to reach it.

Add the destination:

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupScreen
import com.inscopexlabs.gitana.bbranch.setup.TaskSetupViewModel
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen

private enum class BridgeDestination {
    STATUS,
    SESSION,
    APPROVALS,
    AUDIT,
    SETUP,
    BBRANCH,
    BBRANCH_SETUP,
}
```

Add the graph as a parameter of `BridgeNavHost`, if the shell does not have it yet:

```kotlin
@Composable
fun BridgeNavHost(
    approvalDecider: ApprovalDecider,
    auditPort: AuditHistoryPort,
    setupPort: SetupPort,
    sessionFlowPort: SessionFlowPort,
    serviceHealth: StateFlow<ServiceHealth>,
    serviceControl: ServiceControl,
    clipboardCopier: SensitiveClipboardCopier,
    buildBranchGraph: BuildBranchGraph?,
) {
```

Build the two ViewModels and hold the draft that is opened:

```kotlin
    val buildBranchViewModel: BuildBranchViewModel? = buildBranchGraph?.let { graph ->
        viewModel(
            factory = viewModelFactory {
                initializer {
                    graph.buildViewModel(createSavedStateHandle())
                }
            },
        )
    }
    val taskSetupViewModel: TaskSetupViewModel? = buildBranchGraph?.let { graph ->
        viewModel(
            factory = viewModelFactory {
                initializer {
                    graph.buildTaskSetupViewModel(createSavedStateHandle())
                }
            },
        )
    }
    var setupDraftId by remember { mutableStateOf<String?>(null) }
```

Draw the two screens:

```kotlin
                BridgeDestination.BBRANCH -> buildBranchViewModel?.let { viewModel ->
                    BuildBranchScreen(
                        viewModel = viewModel,
                        onStartSetup = {
                            setupDraftId = null
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                        onOpenDraft = { draftId ->
                            setupDraftId = draftId
                            destination = BridgeDestination.BBRANCH_SETUP
                        },
                    )
                }
                BridgeDestination.BBRANCH_SETUP -> taskSetupViewModel?.let { viewModel ->
                    TaskSetupScreen(
                        viewModel = viewModel,
                        draftId = setupDraftId,
                        onFinished = { destination = BridgeDestination.BBRANCH },
                    )
                }
```

> The wizard opens the draft that the operator chose. `draftId = null` starts a new one.

### 2.4 `app/src/main/res/values/strings.xml`

```xml
<string name="nav_bbranch">Build Branch</string>
```

The strings of the wizard itself live in the module (`bbranch/src/main/res/values/strings.xml`)
and need no string of the host application.

---

## 3. Where the module stores what

| What | Where |
|---|---|
| the collected output file | `filesDir/bbranch/<taskId>/<fileName>` |
| the record of the task | `filesDir/bbranch/task/task.txt` |
| the record of a collected artifact | `filesDir/bbranch/artifacts/<taskId>/<fileName>.record` |
| **the draft of the setup** | `filesDir/bbranch/drafts/<taskId>.json` |
| **the published contract** | `filesDir/bbranch/contracts/<taskId>.json` |
| **the template of the operator** | `filesDir/bbranch/templates/<templateId>.json` |
| **the repository history** | `filesDir/bbranch/repositories/history.json` (`version = 1`) |
| **the saved GitHub token (ADD-004, optional)** | `noBackupFilesDir/bbranch/credentials/github_token.enc` (AES-256-GCM ciphertext wrapped by non-exportable Android Keystore key; excluded from backups/transfers via `noBackupFilesDir`, `allowBackup="false"`, `backup_rules.xml`, and `data_extraction_rules.xml`) |

The draft carries the repository, the title, the objective, the checklist, the declared
files, the attached inputs and the answer about the agent. **It never carries the token**,
because the model of the draft has no field for it. Typing a token into the UI field updates
memory only; writing to `github_token.enc` happens strictly on explicit user Save/Replace.

---

## 4. What the operator sees

The Build Branch screen now carries the list of the drafts and the button **Set up a
task**. The wizard walks through five steps:

1. **Repository** — the repository and the token, with a **Test connection** that says
   what is missing ("The token cannot write the contents of the repository. Give the token
   the permission Contents: read and write and try again.").
2. **Task** — the title, the objective, a template picker, the checklist of the success
   criteria and the optional inputs.
3. **Deliverables** — the list editor. The media type, the validator and the encoding are
   inferred from the extension and can be changed. The path tree shows where the files will
   land.
4. **Agent capabilities** — one plain question. The answer decides the transport of the
   contract. *It can write files but not use git* is shown, but disabled.
5. **Review** — the summary, the protected actions, the contract and its digest, and the
   button **Publish contract**.

Every problem of the contract of stage 1 is shown **on the step that owns the field**.

---

## 5. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries **182 unit tests**, all green, among them the 40 new tests of the
wizard: the contract that the draft produces, the store of the drafts, the wizard itself
and the Compose UI test of the walk through the steps.

The manual demonstration is described in [../poc-runbook.md](../poc-runbook.md).
