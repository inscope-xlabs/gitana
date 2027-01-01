import java.security.MessageDigest

plugins {
  alias(libs.plugins.android.library)
  alias(libs.plugins.kotlin.compose)
}

// RORG (Repository Operations Gateway) is a module of the Gitana application.
// It declares no Activity, no Application class and no launcher entry.
android {
  namespace = "com.inscopexlabs.gitana.rorg"

  compileSdk { version = release(36) { minorApiLevel = 1 } }

  defaultConfig { minSdk = 26 }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }

  buildFeatures { compose = true }
}

// Package the exact Phase 3 Cloudflare Worker ES modules and D1 migration SQL
// from modules/rorg/gateway/ directly into APK assets (no duplicated source files,
// excludes memory-store.mjs and test/).
abstract class SyncRorgGatewayAssetsTask : DefaultTask() {
  @get:InputDirectory
  @get:PathSensitive(PathSensitivity.RELATIVE)
  abstract val gatewayRootDir: DirectoryProperty

  @get:OutputDirectory
  abstract val outputDir: DirectoryProperty

  @TaskAction
  fun syncAssets() {
    val root = gatewayRootDir.get().asFile
    val out = outputDir.get().asFile.resolve("rorg_gateway")
    out.deleteRecursively()
    val allowedRelativePaths = listOf(
      "src/worker.mjs",
      "src/gateway.mjs",
      "src/control-plane.mjs",
      "src/data-plane.mjs",
      "src/data-plane-text.mjs",
      "src/github-adapter.mjs",
      "src/pat-verifier.mjs",
      "src/crypto.mjs",
      "src/validation.mjs",
      "src/response.mjs",
      "src/types.mjs",
      "src/adapters/cloudflare-d1-store.mjs",
      "migrations/0001_init.sql",
    ).sorted()
    val fileChecksums = linkedMapOf<String, String>()
    for (rel in allowedRelativePaths) {
      val srcFile = root.resolve(rel)
      require(srcFile.isFile) { "Missing required RORG gateway asset: ${srcFile.path}" }
      val bytes = srcFile.readBytes()
      val hash = MessageDigest.getInstance("SHA-256")
        .digest(bytes)
        .joinToString("") { "%02x".format(it) }
      fileChecksums[rel] = hash
      val dstFile = out.resolve(rel)
      dstFile.parentFile?.mkdirs()
      srcFile.copyTo(dstFile, overwrite = true)
    }
    val aggregateInput = fileChecksums.entries.joinToString("\n") { "${it.key}:${it.value}" }
    val aggregateHash = MessageDigest.getInstance("SHA-256")
      .digest(aggregateInput.toByteArray(Charsets.UTF_8))
      .joinToString("") { "%02x".format(it) }
    val filesJson = fileChecksums.entries.joinToString(",\n") { "    \"${it.key}\": \"${it.value}\"" }
    val manifestJson = """
      |{
      |  "bundleVersion": "1.0.0",
      |  "mainModule": "worker.mjs",
      |  "compatibilityDate": "2026-12-01",
      |  "checksumSha256": "$aggregateHash",
      |  "files": {
      |$filesJson
      |  }
      |}
    """.trimMargin() + "\n"
    out.resolve("bundle-manifest.json").writeText(manifestJson, Charsets.UTF_8)
  }
}

val syncRorgGatewayAssets = tasks.register<SyncRorgGatewayAssetsTask>("syncRorgGatewayAssets") {
  gatewayRootDir.set(rootProject.layout.projectDirectory.dir("modules/rorg/gateway"))
}

androidComponents {
  onVariants { variant ->
    variant.sources.assets?.addGeneratedSourceDirectory(
      syncRorgGatewayAssets,
      SyncRorgGatewayAssetsTask::outputDir,
    )
  }
}

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  // Android platform provides org.json at runtime; unit tests need it on the JVM classpath.
  testImplementation(libs.org.json)
}
