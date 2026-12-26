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

// Versions are <major>.<minor>.<patch>, with -debug.<counter> on debug builds. major.minor is
// appVersion in gradle.properties. CI passes VERSION_NAME and DEBUG_BUILD_NUMBER from
// scripts/version.sh; a local or AI Studio build without them is <major>.<minor>.0-debug.local.
val appVersionName: String = providers.environmentVariable("VERSION_NAME")
  .map { it.trim() }
  .orElse(providers.gradleProperty("appVersion").map { "$it.0" })
  .get()

val debugBuildNumber: String = providers.environmentVariable("DEBUG_BUILD_NUMBER")
  .map { it.trim() }
  .orElse("local")
  .get()

android {
  namespace = "com.inscopexlabs.gitana.gitbridge"
  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig {
    applicationId = "com.inscopexlabs.gitana"
    minSdk = 26
    targetSdk = 36
    versionCode = appVersionCode
    versionName = appVersionName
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
      isMinifyEnabled = false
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
      // A separate app ID, so the debug and release builds install side by side.
      applicationIdSuffix = ".debug"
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
  implementation(project(":rorg"))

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
