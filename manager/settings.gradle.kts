@file:Suppress("UnstableApiUsage")

enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven("https://jitpack.io")
        // Maven Central is not reachable from every network; this mirror serves
        // the same coordinates, including the ADB pairing native library.
        maven("https://maven.aliyun.com/repository/public")
    }
}

rootProject.name = "LAToolsPrivilege"
include(":app")
