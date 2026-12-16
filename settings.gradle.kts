pluginManagement {
    repositories {
        google()
        mavenCentral()          // the Chaquopy plugin is published here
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

rootProject.name = "boostimise-android"
include(":app", ":core")
