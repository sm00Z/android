// SPDX-License-Identifier: MIT
pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io") {	// only the cable's driver comes from here
            content { includeGroup("com.github.mik3y") }
        }
    }
}
rootProject.name = "sm00Z-android"
include(":app")
