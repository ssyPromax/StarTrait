import java.security.KeyStore
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localSettings = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}
val releaseStore = (providers.environmentVariable("STARTRAIT_KEYSTORE").orNull
    ?: localSettings.getProperty("startrait.keystore"))
    ?.takeIf { it.isNotBlank() }?.let { rootProject.file(it) }

android {
    namespace = "com.starlens.ar"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.startrait.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 17
        versionName = "1.2.13"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        // Historical releases used the Android debug credentials. Never inherit
        // the machine-specific debug store, even when no release path is set.
        val defaults = getByName("debug")
        create("starTraitRelease") {
            storeFile = releaseStore
            storeType = "PKCS12"
            keyAlias = "androiddebugkey"
            storePassword = providers.environmentVariable("STARTRAIT_STORE_PASSWORD").orNull
                ?: defaults.storePassword
            keyPassword = providers.environmentVariable("STARTRAIT_KEY_PASSWORD").orNull
                ?: storePassword
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("starTraitRelease")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

val verifyStarTraitSigner = tasks.register("verifyStarTraitSigner") {
    val hasSigningOverride = providers.gradleProperty("android.injected.signing.store.file").isPresent
    val signing = android.signingConfigs.getByName("starTraitRelease")
    val file = signing.storeFile
    val alias = signing.keyAlias
    val password = signing.storePassword
    doLast {
        check(!hasSigningOverride) { "Use the verified StarTrait release signing configuration." }
        check(file != null && file.isFile) {
            "Set STARTRAIT_KEYSTORE or startrait.keystore in local.properties to the original release keystore."
        }
        val store = KeyStore.getInstance("PKCS12")
        file.inputStream().use { store.load(it, password?.toCharArray()) }
        check(store.isKeyEntry(alias)) { "StarTrait release signing key is missing." }
        val cert = store.getCertificate(alias)
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(cert.encoded)
            .joinToString("") { "%02X".format(it) }
        check(fingerprint == "0076B1B49565951562EF1C05709C3EB83F7169FBFA2DA2DBAB54ACE1BA900587") {
            "Signing certificate does not match StarTrait v1.2.10 and v1.2.11."
        }
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) {
    it.lifecycleTasks.registerPreBuild(verifyStarTraitSigner)
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.activity:activity-compose:1.10.1")

    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // CameraX for live rear-camera AR stargazing preview & photo capture
    val cameraXVersion = "1.4.1"
    implementation("androidx.camera:camera-core:$cameraXVersion")
    implementation("androidx.camera:camera-camera2:$cameraXVersion")
    implementation("androidx.camera:camera-lifecycle:$cameraXVersion")
    implementation("androidx.camera:camera-view:$cameraXVersion")

    // EXIF parsing for focal length / FOV estimation in uploaded star photos
    implementation("androidx.exifinterface:exifinterface:1.3.7")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    testImplementation("junit:junit:4.13.2")
}
