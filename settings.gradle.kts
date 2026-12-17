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

rootProject.name = "CarLauncherObd"

include(
    ":app",
    ":core-contracts",
    ":core-ui",
    ":core-system",
    ":feature-obd",
    ":feature-dtc",
    ":feature-optimizer",
    ":feature-launcher"
)
