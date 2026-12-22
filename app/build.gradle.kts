plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
}

// Android refuses to install a build whose versionCode is not higher than the installed one, so the
// code must rise with every build. It is the minutes since 2025-01-01 UTC, which rises on every
// build, on CI and on a developer machine alike, and stays far below the Int limit. CI passes
// VERSION_CODE, which Gradle tracks as a configuration input, so a cached configuration is not
// reused with an old code. Set VERSION_CODE to pin a value.
val appVersionCode: Int = providers.environmentVariable("VERSION_CODE")
  .map { it.trim().toInt() }
  .orElse(providers.provider { ((System.currentTimeMillis() / 1000L - 1_735_689_600L) / 60L).toInt() })
  .get()

// Debug builds are named 0.1.0-debug.<counter>. CI passes DEBUG_BUILD_NUMBER (the workflow's run
// number, which rises by one on every run); a local or AI Studio build without it is named
// 0.1.0-debug.local.
val debugBuildNumber: String = providers.environmentVariable("DEBUG_BUILD_NUMBER")
  .map { it.trim() }
  .orElse("local")
  .get()

// R8 is on for release builds unless GITANA_MINIFY is set to false (see docs/r8-rules.md).
val minifyRelease: Boolean = providers.environmentVariable("GITANA_MINIFY")
  .map { it.trim().toBoolean() }
  .orElse(true)
  .get()

android {
  namespace = "com.inscopexlabs.gitana.gitbridge"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.inscopexlabs.gitana"
    minSdk = 26
    targetSdk = 36
    versionCode = appVersionCode
    versionName = "0.1.0"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      // R8 shrinks, optimises and obfuscates the release build, and AGP puts the mapping file in the
      // .aab for Play. Rules live in proguard-rules.pro and grow per docs/r8-rules.md. Set the
      // environment variable GITANA_MINIFY=false (a Build Release APK input) to build without R8,
      // for example to tell an R8 problem from an app problem.
      isMinifyEnabled = minifyRelease
      isShrinkResources = minifyRelease
      // Play Console asks for native debug symbols when the bundle holds .so files (they come from
      // dependencies). This packs a symbol table into the .aab so native crashes can be read. It
      // changes no code and no behaviour of the app.
      ndk { debugSymbolLevel = "SYMBOL_TABLE" }
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      versionNameSuffix = "-debug.$debugBuildNumber"
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures { compose = true }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  implementation(project(":bridge:contracts"))
  implementation(project(":bridge:core"))
  implementation(project(":bridge:github"))
  implementation(project(":bridge:vault"))
  implementation(project(":bridge:storage"))
  implementation(project(":bridge:local"))
  implementation(project(":bridge:relay"))
  implementation(project(":task:contract"))
  implementation(project(":bbranch"))

  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.room.runtime)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  testImplementation(libs.androidx.test.ext.junit)
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}
