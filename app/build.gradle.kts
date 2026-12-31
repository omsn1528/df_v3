import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.Properties

plugins {
    id("com.android.application")
}

val localDebugKeystore = file("${rootDir}/debug.keystore")
val keystorePropsFile = file("${rootDir}/keystore.properties")
val keystoreProps = Properties().apply {
    if (keystorePropsFile.exists()) {
        keystorePropsFile.inputStream().use { load(it) }
    }
}

fun resolveReleaseSigning(name: String, vararg envNames: String): String? =
    keystoreProps.getProperty(name)?.takeIf { it.isNotBlank() }
        ?: envNames.firstNotNullOfOrNull { System.getenv(it)?.takeIf { v -> v.isNotBlank() } }

val releaseStorePath = resolveReleaseSigning("storeFile", "DATAFLOW_KEYSTORE_PATH", "DATAFLOW_KEYSTORE_FILE", "KEYSTORE_PATH")
val releaseStorePass = resolveReleaseSigning("storePassword", "DATAFLOW_KEYSTORE_PASSWORD", "KEYSTORE_PASSWORD")
val releaseKeyAlias = resolveReleaseSigning("keyAlias", "DATAFLOW_KEY_ALIAS", "KEY_ALIAS")
val releaseKeyPass = resolveReleaseSigning("keyPassword", "DATAFLOW_KEY_PASSWORD", "KEY_PASSWORD")
val hasReleaseSigning = !releaseStorePath.isNullOrBlank() &&
    !releaseStorePass.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPass.isNullOrBlank() &&
    file(releaseStorePath).exists()

if (project.findProperty("requireReleaseSigning")?.toString()?.equals("true", ignoreCase = true) == true && !hasReleaseSigning) {
    throw GradleException(
        "Release signing is required but not configured. Provide keystore.properties or KEYSTORE_PATH/KEYSTORE_PASSWORD/KEY_ALIAS/KEY_PASSWORD."
    )
}

android {
    namespace = "app.viday"
    compileSdk = 36

    buildFeatures {
        resValues = true
    }

    defaultConfig {
        applicationId = "app.viday"
        minSdk = 24
        targetSdk = 36
        versionCode = project.findProperty("ciVersionCode")?.toString()?.toIntOrNull() ?: 6
        versionName = "2.4"
        val buildDateStr = (project.findProperty("ciBuildDate")?.toString()?.takeIf { it.isNotBlank() })
            ?: LocalDate.now(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US))
        resValue("string", "build_date", buildDateStr)
    }

    val hasNativeLibs = file("src/main/jniLibs").takeIf { it.exists() }
        ?.walkTopDown()
        ?.any { it.isFile && it.extension == "so" } == true
    val splitAbiRequested = project.findProperty("splitAbiApks")?.toString()?.equals("true", ignoreCase = true) == true
    if (hasNativeLibs || splitAbiRequested) {
        splits {
            abi {
                isEnable = true
                reset()
                include("armeabi-v7a", "arm64-v8a", "x86_64")
                isUniversalApk = true
            }
        }
    }

    signingConfigs {
        if (localDebugKeystore.exists()) {
            create("debugConfig") {
                storeFile = localDebugKeystore
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = file(releaseStorePath!!)
                storePassword = releaseStorePass
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPass
            }
        }
    }

    buildTypes {
        debug {
            if (localDebugKeystore.exists()) {
                signingConfig = signingConfigs.getByName("debugConfig")
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            if (hasReleaseSigning) {
                signingConfig = signingConfigs.getByName("release")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
        isCoreLibraryDesugaringEnabled = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")
    implementation("androidx.core:core-ktx:1.18.0")
    testImplementation("junit:junit:4.13.2")
}
