/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file settings.gradle.kts
 * @module host/android/sdk
 * @brief Gradle project settings for standalone KTOS Android USB 2.0 SDK
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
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
    }
}

rootProject.name = "ktos-usb2-sdk-project"
include(":ktos-usb2-sdk")
