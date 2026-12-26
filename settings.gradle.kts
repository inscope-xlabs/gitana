pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
  }
}

rootProject.name = "GitanaToolBridge"

include(":app")
include(
  ":bridge:contracts",
  ":bridge:core",
  ":bridge:github",
  ":bridge:vault",
  ":bridge:storage",
  ":bridge:local",
  ":bridge:relay",
)

// Framework-wide contracts, independent of any bridge component.
include(":task:contract")

// Build Branch is a module of this application, not an application of its own.
include(":bbranch")

// Typed git client (GitHub Git Data API + optional JGit local backend).
include(":gitclient")

// RORG (Repository Operations Gateway) module.
include(":rorg")
