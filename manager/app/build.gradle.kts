@file:Suppress("UnstableApiUsage")

import com.google.protobuf.gradle.id

plugins {
    alias(libs.plugins.agp.app)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.lsplugin.apksign)
    alias(libs.plugins.protobuf)
    alias(libs.plugins.rikka.refine)
    id("kotlin-parcelize")
}

val androidCompileSdkVersion = rootProject.extra["androidCompileSdkVersion"] as Int
val androidCompileSdkVersionMinor = rootProject.extra["androidCompileSdkVersionMinor"] as Int
val androidBuildToolsVersion = rootProject.extra["androidBuildToolsVersion"] as String
val androidMinSdkVersion = rootProject.extra["androidMinSdkVersion"] as Int
val androidTargetSdkVersion = rootProject.extra["androidTargetSdkVersion"] as Int
val androidSourceCompatibility = rootProject.extra["androidSourceCompatibility"] as JavaVersion
val androidTargetCompatibility = rootProject.extra["androidTargetCompatibility"] as JavaVersion
val managerVersionCode = rootProject.extra["managerVersionCode"] as Int
val managerVersionName = rootProject.extra["managerVersionName"] as String

val managerPackageName = project.findProperty("LATOOLS_PACKAGE_NAME")?.toString() ?: "com.latools.privilege"
val managerName = project.findProperty("LATOOLS_NAME")?.toString() ?: "LA Privilege"

apksign {
    storeFileProperty = "KEYSTORE_FILE"
    storePasswordProperty = "KEYSTORE_PASSWORD"
    keyAliasProperty = "KEY_ALIAS"
    keyPasswordProperty = "KEY_PASSWORD"
}

protobuf {
    protoc {
        artifact = libs.protobuf.protoc.get().toString()
    }
    generateProtoTasks {
        ofNonTest().forEach { task ->
            task.builtins {
                id("java") {
                    option("lite")
                }
                id("kotlin") {
                    option("lite")
                }
            }
        }
    }
}

android {
    namespace = "com.latools.privilege"

    // The ADB wireless-debugging pairing primitives (SPAKE2/HKDF) are C++.
    ndkPath = "D:/Users/a1234/Desktop/android-ndk-r30"
    ndkVersion = "30.0.16248370"

    externalNativeBuild {
        cmake {
            path = file("src/main/jni/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        debug {
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            vcsInfo.include = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = true
        resValues = true
        compose = true
        // Exposes the prebuilt BoringSSL package to CMake through Prefab.
        prefab = true
    }

    packaging {
        dex {
            useLegacyPackaging = true
        }
        // Shizuku ships useLegacyPackaging for jniLibs for the same reason:
        // the privileged bootstrap is *executed* straight out of the native
        // library dir (<nativeLibraryDir>/libshizuku.so --apk=...), and the
        // server dlopens librish.so from there. With the modern default the
        // libraries stay inside the APK and that directory is empty, so the
        // whole adb/wireless path has nothing to run.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    androidResources {
        generateLocaleConfig = true
    }

    compileSdk {
        version =
            release(androidCompileSdkVersion) {
                minorApiLevel = androidCompileSdkVersionMinor
            }
    }
    buildToolsVersion = androidBuildToolsVersion

    defaultConfig {
        minSdk = androidMinSdkVersion
        targetSdk = androidTargetSdkVersion
        versionCode = managerVersionCode
        versionName = managerVersionName
        applicationId = managerPackageName

        resValue("string", "app_name", managerName)

        // The vendored shell server is launched through app_process + CLASSPATH,
        // which only reads the primary dex, so its classes must stay there.
        multiDexKeepProguard = file("multidex-keep.pro")

        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_static"
            }
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
        // Community translations are incomplete for a few locales (Burmese,
        // Tagalog, ...). Missing entries simply fall back to the default
        // English resources, so this must not fail the build.
        disable += "MissingTranslation"
    }

    compileOptions {
        sourceCompatibility = androidSourceCompatibility
        targetCompatibility = androidTargetCompatibility
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) {
        it.packaging.resources.excludes.addAll(listOf("META-INF/**", "kotlin/**", "**.bin"))
    }
}

base {
    archivesName.set(
        "${managerName.replace(" ", "_")}_${managerVersionName}_${managerVersionCode}"
    )
}

dependencies {
    testImplementation("junit:junit:4.13.2")

    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.core.splashscreen)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)

    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigationevent.compose)

    // Self-hosted privilege server. The Shizuku client *and* server sources are
    // vendored into this module (rikka.shizuku.* / moe.shizuku.*), so the app
    // hands out privilege on its own — activated once over ADB or root — with
    // no third-party app required.
    implementation(libs.dhizuku.api)
    // Official Dhizuku server-side Binder implementation.  This makes this
    // device-owner app discoverable by unmodified Dhizuku clients.
    implementation("io.github.iamr0s:Dhizuku-SERVER_API:0.1.0")
    implementation(libs.rikka.hidden.compat)
    compileOnly(libs.rikka.hidden.stub)
    implementation(libs.rikka.refine.runtime)
    compileOnly(libs.rikka.refine.annotation)
    implementation(libs.gson)

    implementation(libs.dev.rikka.rikkax.parcelablelist)

    implementation(libs.kotlinx.coroutines.core)

    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    implementation(libs.commonmark.ext.gfm.strikethrough)
    implementation(libs.commonmark.ext.autolink)
    implementation(libs.commonmark.ext.task.list.items)

    implementation(libs.androidx.webkit)

    implementation(libs.hiddenapibypass)

    // BouncyCastle builds the ADB key certificate (Shizuku uses the same).
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")

    // Helpers the ported Shizuku pairing/starter code uses (unsafeLazy, BuildUtils)
    // and ShizukuSettings' AppCompatDelegate reference.
    implementation("dev.rikka.rikkax.core:core-ktx:1.4.1")
    implementation("androidx.appcompat:appcompat:1.7.0")

    // Standalone Conscrypt: the pairing handshake needs to export keying material
    // from the TLS session, and the platform's
    // com.android.org.conscrypt.Conscrypt.exportKeyingMaterial is not reachable
    // from an app on Android 17 (NoSuchMethodError). Shizuku ships the standalone
    // library as well; its org.conscrypt.Conscrypt is public API.
    implementation("org.conscrypt:conscrypt-android:2.5.2")

    // Prebuilt BoringSSL, used by the ADB pairing native library.
    implementation("io.github.vvb2060.ndk:boringssl:20250114")

    implementation(libs.miuix.ui)
    implementation(libs.miuix.icons)
    implementation(libs.miuix.nav)
    implementation(libs.miuix.preference)
    implementation(libs.miuix.blur)

    implementation(platform(libs.okhttp.bom))
    implementation(libs.okhttp)

    implementation(libs.material.kolor)

    implementation(libs.appiconloader)

    // Boot image inspection helpers (module/boot tooling in core/tasks).
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.protobuf.kotlin.lite)
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3Api",
            "-opt-in=androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}
