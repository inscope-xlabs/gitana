plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
}

// Build Branch is a module of the Gitana application, not an application of its own.
//
// It declares no Activity, no Application class and no launcher entry. The host app decides
// when the Build Branch screen is shown and owns the navigation that reaches it; see
// bbranch/docs/integration/ for the exact edits the integrating agent has to apply outside
// this module.
//
// The module depends on exactly one other Gitana module, :task:contract (pilot MOD-3 / ADD-005).
// It still does not couple to bridge relay, session, approval or credential flows.

android {
  namespace = "com.inscopexlabs.gitana.bbranch"

  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig { minSdk = 26 }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures { compose = true }

  // The normative schemas of POC v3.1 live beside the documents that publish them, under
  // docs/build-branch/v3.1/schemas. The module packages that directory, so the device
  // validates against the very documents that the repository publishes and the two can
  // never drift apart.
  sourceSets {
    getByName("main") {
      resources.srcDir(rootProject.file("docs/build-branch/v3.1/schemas"))
    }
  }

  // Robolectric needs the merged resources of this module to resolve the module own R class.
  testOptions { unitTests { isIncludeAndroidResources = true } }
}

dependencies {
  implementation(project(":task:contract"))
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  // The provider adapter parses the answers of the provider with org.json, which the
  // Android platform provides at runtime and the unit test needs on the classpath.
  testImplementation(libs.org.json)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.ext.junit)
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}
