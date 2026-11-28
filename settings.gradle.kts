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
        // USB-последовательный порт (usb-serial-for-android) публикуется на JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}

rootProject.name = "TS18Player"
include(":app")
include(":phone")
