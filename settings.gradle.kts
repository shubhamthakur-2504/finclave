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
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "FinClave"
include(":app")      // The real app (com.finclave.app)
include(":parsers")  // Pure-Kotlin parsing logic, unit-tested on the JVM
include(":spike")    // Phase 0 logger (com.finclave.logger), kept installable alongside the app
