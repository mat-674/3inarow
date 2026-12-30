plugins {
    id("com.android.application")
}

/* Отладочные прогоны (--ez selftest / genaudit / dump) в релиз не входят:
   это ~18 КБ кода и строк в APK, которые в игре не вызываются. Собрать
   релиз вместе с ними — как раньше — можно флагом:

       .\gradlew.bat assembleRelease -Pryad.devtools=true

   Debug-сборка держит их всегда. */
val devtools = (findProperty("ryad.devtools") as String?)?.toBoolean() ?: false
// The reusable AArch64 board core is opt-in so JVM tests and ordinary builds
// remain usable on machines without an Android NDK.
val nativeCore = (findProperty("ryad.native") as String?)?.toBoolean() ?: false

// Stable tags use vMAJOR.MINOR.PATCH. Keep the ordering in sync with UpdateFeed.
val appVersion = providers.gradleProperty("ryad.version").getOrElse("1.0.0")
val parts = appVersion.split('.')
require(parts.size == 3 && parts.all { it.matches(Regex("0|[1-9][0-9]{0,3}")) }) {
    "Expected ryad.version=MAJOR.MINOR.PATCH"
}
val (major, minor, patch) = parts.map(String::toInt)
require(major <= 2099 && minor <= 999 && patch <= 999)
val appCode = major * 1_000_000 + minor * 1_000 + patch
require(appCode > 0)

// A local build has no update channel unless its owner opts in.
val repo = providers.gradleProperty("ryad.repo").getOrElse("")
require(repo.isEmpty() || (repo.matches(Regex("[A-Za-z0-9-]+/[A-Za-z0-9_.-]+")) &&
    repo.substringAfter('/') !in listOf(".", ".."))) { "Expected ryad.repo=OWNER/REPOSITORY" }

android {
    namespace = "ru.boboba.ryad"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.boboba.ryad"
        minSdk = 26
        targetSdk = 36
        versionCode = appCode
        versionName = appVersion
        buildConfigField("String", "UPDATE_REPO", "\"$repo\"")

        buildConfigField("boolean", "DEVTOOLS", devtools.toString())
    }

    bundle.language.enableSplit = false

    buildFeatures {
        buildConfig = true
    }

    if (nativeCore) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
            }
        }
        defaultConfig {
            externalNativeBuild {
                cmake {
                    abiFilters += "arm64-v8a"
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Sign the unsigned release with apksigner outside Gradle (see release.yml).
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        /* Файлы kotlin_builtins в папке kotlin — это встроенные описания
           типов стандартной библиотеки для kotlin-reflect и
           kotlinx-metadata. Игра рефлексию не использует (в
           proguard-rules.pro так и написано), поэтому в APK это 12 КБ
           мёртвого груза. */
        resources.excludes += "kotlin/**"
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
