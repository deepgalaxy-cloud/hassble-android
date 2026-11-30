plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "dev.eigger.hassble"
    compileSdk = 35

    defaultConfig {
        applicationId = "dev.eigger.hassble"
        minSdk = 26
        targetSdk = 35
        versionCode = 93
        versionName = "1.8.11"
    }

    buildTypes {
        release {
            isDebuggable = false
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        create("private") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isMinifyEnabled = false
        }
    }

    applicationVariants.all {
        val variant = this
        variant.outputs.all {
            val output = this as com.android.build.gradle.api.ApkVariantOutput
            output.outputFileName = "HassBle-v${variant.versionName}-${variant.buildType.name}.apk"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            // Native library included by datastore-preferences.
            // Keep its debug symbols to avoid an NDK strip warning.
            keepDebugSymbols += "**/libdatastore_shared_counter.so"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation("androidx.compose.material:material-icons-extended")
    implementation(libs.androidx.browser)

    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kaml)
    implementation(libs.exp4j)
    implementation(libs.datastore.preferences)
    implementation(libs.nordic.ble)
    implementation(libs.nordic.ble.scanner)
    implementation(libs.okhttp)

    testImplementation("junit:junit:4.13.2")
}

// AAB(Android App Bundle) output filename follows the APK naming convention.
// ApkVariantOutput does not apply to AAB, so rename after bundle task completion.
tasks.whenTaskAdded {
    if (name.startsWith("bundle") && (name.endsWith("Release") || name.endsWith("Debug") || name.endsWith("Private"))) {
        val buildTypeName = when {
            name.endsWith("Release") -> "release"
            name.endsWith("Private") -> "private"
            else -> "debug"
        }
        doLast {
            val outDir = project.layout.buildDirectory
                .dir("outputs/bundle/$buildTypeName")
                .get().asFile
            val versionName = android.defaultConfig.versionName
            outDir.listFiles()
                ?.firstOrNull { it.extension == "aab" }
                ?.renameTo(File(outDir, "HassBle-v${versionName}-${buildTypeName}.aab"))
        }
    }
}
