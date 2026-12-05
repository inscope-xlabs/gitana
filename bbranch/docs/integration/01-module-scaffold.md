# Integration guide — stage 1 (module scaffold)

**Audience:** the Gitana AI agent that owns the host application.
**Scope:** every file that the Build Branch module needs outside `bbranch/`.

The Build Branch module is delivered entirely inside `bbranch/`. This module has no
Activity, no Application class and no launcher entry, so nothing outside the module root is
touched by the module itself. The host application owns the navigation that reaches the
Build Branch screen, the composition root that builds it, and the module registration in the
Gradle build.

Until the edits below are applied, the module is **not compiled** by the build: the Gradle
build only knows the modules that `settings.gradle.kts` includes, and `settings.gradle.kts`
is outside the module root.

---

## 1. Register the module in the Gradle build

### `settings.gradle.kts`

Add the Build Branch module to the module list, next to the other `include` statements.

```kotlin
// Build Branch is a module of this application, not an application of its own.
include(":bbranch")
```

### `app/build.gradle.kts`

Add the module to the dependencies of the application, next to the other project
dependencies.

```kotlin
dependencies {
  implementation(project(":bbranch"))
  // ...
}
```

Nothing else in the build has to change. The module uses only the libraries that are already
in `gradle/libs.versions.toml`, so no version catalog entry is added.

---

## 2. Build the screen in the host application

The module exposes one composable and one ViewModel. The host application owns the
navigation entry and the object graph.

### 2.1 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/MainActivity.kt`

The activity already reads the process-wide graph from the application. Add the Build Branch
graph and pass it to the navigation shell.

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboard
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchClipboardAndroid
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchScreen
import com.inscopexlabs.gitana.bbranch.ui.BuildBranchViewModel

// inside onCreate, next to the existing "graph" lookup:
val buildBranchGraph = (application as? BridgeApplication)?.buildBranchGraph
val buildBranchClipboard: BuildBranchClipboard = BuildBranchClipboardAndroid(this)

// inside setContent, next to BridgeNavHost:
BuildBranchScreen(
    viewModel = buildBranchGraph.buildViewModel(buildBranchClipboard),
)
```

> The exact shape of the factory call follows the delivery stage. Stage 1 only declares the
> scaffold; stage 2 and later fill the factory in. Keep the call site stable and adjust the
> argument list when the factory changes.

### 2.2 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/BridgeApplication.kt`

The application owns the process-wide graph. Add the Build Branch graph next to the bridge
graph.

```kotlin
import com.inscopexlabs.gitana.bbranch.di.BuildBranchGraph

class BridgeApplication : Application() {
    val bridgeGraph: BridgeGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BridgeGraph(applicationContext)
    }

    val buildBranchGraph: BuildBranchGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        BuildBranchGraph(applicationContext)
    }
    // ...
}
```

### 2.3 `app/src/main/kotlin/com/inscopexlabs/gitana/gitbridge/ui/navigation/BridgeNavHost.kt`

The shell owns the destinations. Add a Build Branch destination and a navigation item.

```kotlin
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

// inside BridgeNavHost, next to the other viewModel(...) calls:
val buildBranchViewModel: BuildBranchViewModel = viewModel(
    factory = viewModelFactory {
        initializer { buildBranchGraph.buildViewModel(buildBranchClipboard) }
    },
)

// inside the NavigationBar:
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

// inside the content block:
BridgeDestination.BBRANCH -> BuildBranchScreen(viewModel = buildBranchViewModel)
```

The `BridgeNavHost` signature gains two parameters, `buildBranchGraph` and
`buildBranchClipboard`. They are passed down from `MainActivity`, in the same way that
`approvalDecider`, `auditPort`, `setupPort`, `sessionFlowPort`, `serviceHealth`,
`serviceControl` and `clipboardCopier` are passed today.

### 2.4 `app/src/main/res/values/strings.xml`

The navigation label is a string of the host application, like every other navigation label.

```xml
<string name="nav_bbranch">Build Branch</string>
```

---

## 3. Optional: opening a collected file with another application

Stage 2 of the POC lets the operator inspect a collected file inside the app, so no provider
is needed. If the product decision is to open the collected file with another application
instead, the host application has to add a `FileProvider`:

1. `app/src/main/res/xml/file_paths.xml` with the `files-path` of the application.
2. A `<provider>` entry in the application manifest.
3. An intent that carries the `content://` URI of the collected file.

This is deliberately left to the host application: the module must not declare a provider on
its own, because a library module cannot know the application id of the app that hosts it.

---

## 4. Verification

```bash
./gradlew :bbranch:assembleDebug        # the module compiles
./gradlew :bbranch:testDebugUnitTest    # the module tests pass
./gradlew :app:assembleDebug            # the application still builds with the module
```

After the integration, the Build Branch screen is reachable from the bottom navigation of the
Gitana application and shows the empty state until a task is created.
