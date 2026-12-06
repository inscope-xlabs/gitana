# Integration guide — stage 4 (secondary files at Standard 1)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

This stage makes the module independent of the host application and durable across restarts:

1. the module brings its own clipboard, so the host application no longer has to hand one over;
2. the task record is written into the private storage of the app, so the operator finds the
   task again after the app was closed;
3. the screen reconciles the stored task with the provider when it opens.

The integration of stage 3 still applies, with one simplification and one addition.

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

**The clipboard is not needed any more.** The module brings its own, and it marks the copied
instructions as sensitive on Android 13 and later.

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

> If the host application prefers its own clipboard, it can still pass one:
> `BuildBranchGraph(context = applicationContext, clipboard = BuildBranchClipboard { ... })`.

### 2.2 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

Unchanged against stage 3:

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

Unchanged against stage 3:

```kotlin
private enum class BridgeDestination {
    STATUS,
    SESSION,
    APPROVALS,
    AUDIT,
    SETUP,
    BBRANCH,
}

val buildBranchViewModel: BuildBranchViewModel = viewModel(
    factory = viewModelFactory {
        initializer {
            buildBranchGraph.buildViewModel(createSavedStateHandle())
        }
    },
)

// inside the content block:
BridgeDestination.BBRANCH -> BuildBranchScreen(viewModel = buildBranchViewModel)
```

### 2.4 `app/src/main/res/values/strings.xml`

```xml
<string name="nav_bbranch">Build Branch</string>
```

---

## 3. Where the module stores what

| What | Where |
|---|---|
| the collected output file | `filesDir/bbranch/<taskId>/<fileName>` |
| the record of the task | `filesDir/bbranch/task/task.txt` |
| the record of a collected artifact | `filesDir/bbranch/artifacts/<taskId>/<fileName>.record` |
| the GitHub token | nowhere: it is only in the memory of the process |

Nothing is written outside the private storage of the app, and the token is not written at
all.

---

## 4. Verification

```bash
./gradlew :bbranch:assembleDebug
./gradlew :bbranch:testDebugUnitTest
./gradlew :app:assembleDebug
```

The module carries 76 unit tests, among them the durable record and the restart
reconciliation.

The manual demonstration is described in [../poc-runbook.md](../poc-runbook.md), and the
evidence of a successful run is written down in [../manual-test-record.md](../manual-test-record.md).
