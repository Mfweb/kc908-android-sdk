/*
 * Copyright (c) 2026 Mfweb <h@i2s.io>
 * SPDX-License-Identifier: MIT
 *
 * @file build.gradle.kts
 * @module host/android/sdk/ktos-usb2-sdk
 * @brief Android Library (AAR), NDK JNI build, and Maven publishing configuration
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-03
 */
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
    id("maven-publish")
}

group = providers.gradleProperty("ktos.sdk.group").orElse("com.mfweb.ktos").get()
version = providers.gradleProperty("ktos.sdk.version").orElse("1.1.0").get()

android {
    namespace = "com.mfweb.ktos.usb2"
    compileSdk = 34
    buildToolsVersion = "34.0.0"
    ndkVersion = "25.1.8937393"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")

        externalNativeBuild {
            ndkBuild {
                abiFilters("arm64-v8a", "armeabi-v7a")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "consumer-rules.pro"
            )
        }
    }

    externalNativeBuild {
        ndkBuild {
            path = file("src/main/cpp/Android.mk")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    publishing {
        singleVariant("release") {
            withSourcesJar()
        }
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

publishing {
    publications {
        register<MavenPublication>("release") {
            groupId = project.group.toString()
            artifactId = "ktos-usb2-sdk"
            version = project.version.toString()

            afterEvaluate {
                from(components["release"])
            }

            pom {
                name.set("KTOS Android USB 2.0 SDK")
                description.set("Android Host (OTG) USB 2.0 High-Speed FunctionFS SDK for KC908 / KTOS.")
                licenses {
                    license {
                        name.set("MIT License")
                        url.set("https://opensource.org/licenses/MIT")
                    }
                }
                developers {
                    developer {
                        id.set("mfweb")
                        name.set("Mfweb")
                        email.set("h@i2s.io")
                    }
                }
            }
        }
    }
}
