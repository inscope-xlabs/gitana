# Integration guide — stage 2 (minimum footprint at Standard 1)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage makes the module functional. The edits of stage 1 still apply, with one addition: the
Build Branch graph now receives the clipboard of the host application, because the module does
not own a clipboard yet (the module clipboard arrives in stage 4).

---

## 1. Register the module in the Gradle build

### `settings.gradle.kts`

```kotlin
// Build Branch is a module of this application, not an application of its own.
include(":bbranch")
```

### `app/build.gradle.kts`

```kotlin
dependencies {
  implementation(project(":bbranch"))
  // ...
}
```

No version catalog entry is added: the module only uses libraries that the application already
has.

---

## 2. Build the screen in the host application

### 2.1 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/BridgeApplication.kt`

The application owns the process-wide graph.

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }

    /**
     * The Build Branch graph.
     *
     * The clipboard of the host application is handed over, so that the copied agent
     * instructions are marked as sensitive on Android 13 and later.
     */
    val buildBranchGraph: BuildBranchGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BuildBranchGraph(
            context = applicationContext,
            clipboard = BuildBranchClipboard { text ->
                AndroidSensitiveClipboardCopier(applicationContext)
                    .copySensitive("Build Branch agent instructions", text)
            },
        )
    }
}
```

The clipboard is a `fun interface`, so a lambda is enough.

### 2.2 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

```kotlin
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen

// inside onCreate:
val buildBranchGraph = (application as? BridgeApplication)?.buildBranchGraph

// inside setContent, next to BridgeNavHost:
if (buildBranchGraph != null) {
    BuildBranchScreen(
        viewModel = buildBranchGraph.buildViewModel(),
    )
}
```

### 2.3 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt`

The shell owns the destinations.

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel

private enum class BridgeDestination {
    STATUS,
    SESSION,
    APPROVALS,
    AUDIT,
    SETUP,
    BBRANCH,
}

// the shell gains two parameters:
fun BridgeNavHost(
    // ... the existing parameters ...
    buildBranchGraph: BuildBranchGraph,
) {
    val buildBranchViewModel: BuildBranchViewModel = viewModel(
        factory = viewModelFactory {
            initializer { buildBranchGraph.buildViewModel() }
        },
    )

    // ... the existing destinations ...

    NavigationBarItem(
        selected = destination == BridgeDestination.BBRANCH,
        onClick = { destination = BridgeDestination.BBRANCH },
        icon = {
            Icon(
                painter = painterResource(R.drawable.ic_approval_notification),
                contentDescription = stringResource(R.string.nav_bbranch),
            )
        },
        label = { Text(stringResource(R.string.nav_bbranch)) },
        modifier = Modifier.testTag("nav_bbranch_tab"),
    )

    // ... inside the content block:
    BridgeDestination.BBRANCH -> BuildBranchScreen(viewModel = buildBranchViewModel)
}
```

### 2.4 `app/src/main/res/values/strings.xml`

```xml
<string name="nav_bbranch">Build Branch</string>
```

---

## 3. What the operator sees

1. The Build Branch destination of the bottom navigation opens the screen.
2. The screen starts in the empty state.
3. The operator enters `owner/name` of a private, disposable test repository, a title, an
   objective and the name of the expected output file, and pastes a fine-grained token.
4. **Create task** provisions the branch `bbranch/<taskId>` and writes `task.json`,
   `TASK.md` and `outputs/.gitkeep` into it.
5. **Copy agent instructions** puts the handoff prompt on the clipboard.
6. **Refresh task** lists what the agent committed.
7. **Collect output** downloads the file, verifies it and stores it on the device.
8. **Delete task branch** asks once more, naming the repository and the branch, and only then
   deletes it.

---

## 4. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```
