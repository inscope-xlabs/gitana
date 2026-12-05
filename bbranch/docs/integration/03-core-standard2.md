# Integration guide — stage 3 (core files at Standard 2)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage replaces the in-memory provider stand-in with the real GitHub adapter and writes
the collected files into the private storage of the app. Two things change in the integration
of stage 2:

1. the graph is built with the real adapter and the real artifact store, so the module talks
   to GitHub as soon as the operator pasted a token;
2. the ViewModel needs the `SavedStateHandle` of the screen, so that the operator input
   survives the process death of the app.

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

### 2.2 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

```kotlin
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

The shell owns the destinations. The ViewModel is created with the saved state handle of the
screen, so that the typed task survives a process death.

```kotlin
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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

fun BridgeNavHost(
    // ... the existing parameters ...
    buildBranchGraph: BuildBranchGraph,
) {
    val buildBranchViewModel: BuildBranchViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                buildBranchGraph.buildViewModel(createSavedStateHandle())
            }
        },
    )

    // ... the navigation item and the content block ...
    BridgeDestination.BBRANCH -> BuildBranchScreen(viewModel = buildBranchViewModel)
}
```

> `createSavedStateHandle()` reads the saved state of the owner. It needs the destination
> to live in a `SavedStateRegistryOwner`, which every `ComponentActivity` is.

### 2.4 `app/src/main/res/values/strings.xml`

```xml
<string name="nav_bbranch">Build Branch</string>
```

---

## 3. What changed for the operator

- The screen talks to the **real** GitHub. The operator pastes a fine-grained token into the
  token field; the token is kept in memory only.
- The collected file is written into `filesDir/bbranch/<taskId>/` and survives a restart of
  the app.
- The typed repository, title, objective and file name survive a process death of the app,
  because they live in the saved state of the screen.

---

## 4. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries 66 unit tests: the task identity and the path policy, the agent prompt
and the task contract, the artifact archive, the workflow, the provider adapter, the state
transitions of the ViewModel and the Compose UI test of the critical flow.
