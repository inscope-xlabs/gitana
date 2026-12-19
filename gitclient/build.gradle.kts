import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/**
 * Typed git-client port with two backends:
 * - GitHub Git Data API (no local .git)
 * - JGit local repository (JVM / app-private workspace)
 *
 * Independent of :bridge tool surface (RTB forbids clone/working-tree in the bridge).
 */
plugins { alias(libs.plugins.kotlin.jvm) }

java {
  sourceCompatibility = JavaVersion.VERSION_11
  targetCompatibility = JavaVersion.VERSION_11
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }

dependencies {
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.jgit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
}
