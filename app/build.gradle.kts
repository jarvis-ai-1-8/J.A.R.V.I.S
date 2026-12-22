import java.security.KeyStore
import java.security.MessageDigest

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("kotlin-kapt")
}

fun propOrEnv(name: String, envName: String): String? =
    (project.findProperty(name) as String?)?.takeIf { it.isNotBlank() }
        ?: System.getenv(envName)?.takeIf { it.isNotBlank() }

val releaseCertSha256Raw = propOrEnv("jarvis.releaseCertSha256", "JARVIS_RELEASE_CERT_SHA256").orEmpty()
val releaseCertSha256Pins = releaseCertSha256Raw
    .split(',', ';', '\n', '\r')
    .map { it.filter(Char::isLetterOrDigit).uppercase() }
    .filter { it.isNotEmpty() }
val normalizedReleaseCertSha256 = releaseCertSha256Pins.joinToString(",")

if (releaseCertSha256Raw.isNotBlank() && (releaseCertSha256Pins.isEmpty() || releaseCertSha256Pins.any { pin ->
        pin.length != 64 || pin.any { it !in '0'..'9' && it !in 'A'..'F' }
    })) {
    throw org.gradle.api.GradleException(
        "Invalid jarvis.releaseCertSha256 / JARVIS_RELEASE_CERT_SHA256: expected a 64-character hex SHA-256 fingerprint (colons/spaces allowed)."
    )
}

val releaseStoreFile = propOrEnv("jarvis.releaseStoreFile", "JARVIS_RELEASE_STORE_FILE")
val releaseStorePassword = propOrEnv("jarvis.releaseStorePassword", "JARVIS_RELEASE_STORE_PASSWORD")
val releaseKeyAlias = propOrEnv("jarvis.releaseKeyAlias", "JARVIS_RELEASE_KEY_ALIAS")
val releaseKeyPassword = propOrEnv("jarvis.releaseKeyPassword", "JARVIS_RELEASE_KEY_PASSWORD")

val validateReleaseCertificatePin = tasks.register("validateReleaseCertificatePin") {
    group = "verification"
    description = "Requires a configured release certificate pin for release builds and verifies a configured release keystore matches it."
    doLast {
        if (releaseCertSha256Pins.isEmpty()) {
            throw org.gradle.api.GradleException(
                "Release builds require a pinned signing certificate. Set -Pjarvis.releaseCertSha256=<SHA-256> " +
                    "or JARVIS_RELEASE_CERT_SHA256 (read it from keytool -list -v -keystore <release.keystore> -alias <alias>)."
            )
        }
        val storePath = releaseStoreFile
        if (!storePath.isNullOrBlank()) {
            val storeFile = file(storePath)
            if (!storeFile.isFile) {
                throw org.gradle.api.GradleException("Release keystore not found: $storePath")
            }
            val alias = releaseKeyAlias
                ?: throw org.gradle.api.GradleException("jarvis.releaseKeyAlias / JARVIS_RELEASE_KEY_ALIAS is required when a release keystore is configured.")
            val storePassword = releaseStorePassword
                ?: throw org.gradle.api.GradleException("jarvis.releaseStorePassword / JARVIS_RELEASE_STORE_PASSWORD is required when a release keystore is configured.")
            val keyPassword = releaseKeyPassword ?: storePassword
            val keyStore = KeyStore.getInstance(KeyStore.getDefaultType())
            storeFile.inputStream().use { input -> keyStore.load(input, storePassword.toCharArray()) }
            val cert = keyStore.getCertificate(alias)
                ?: throw org.gradle.api.GradleException("Release key alias '$alias' was not found in the configured keystore.")
            val sha256 = MessageDigest.getInstance("SHA-256")
                .digest(cert.encoded)
                .joinToString("") { "%02X".format(it) }
            if (sha256 !in releaseCertSha256Pins) {
                throw org.gradle.api.GradleException(
                    "Configured release keystore certificate SHA-256 ($sha256) does not match the pinned release certificate."
                )
            }
            try {
                keyStore.getKey(alias, keyPassword.toCharArray())
            } catch (e: Exception) {
                throw org.gradle.api.GradleException("Could not unlock release key '$alias' with the configured key password.", e)
            }
        }
    }
}

tasks.matching {
    it.name == "preReleaseBuild" || it.name == "packageRelease" || it.name == "bundleRelease"
}.configureEach {
    dependsOn(validateReleaseCertificatePin)
}

android {
    namespace = "com.jarvis.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.jarvis.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"

        ndk {
            abiFilters += listOf("arm64-v8a")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "PINNED_RELEASE_CERT_SHA256", "\"$normalizedReleaseCertSha256\"")
        buildConfigField("String", "VERIFICATION_ENDPOINT", "\"\"")
        buildConfigField("String", "DEVELOPER_NAME", "\"Balaram Reddy\"")
        buildConfigField("String", "COPYRIGHT_OWNER", "\"Balaram Reddy\"")
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        viewBinding = true
        buildConfig = true
    }
}

dependencies {
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.cardview:cardview:1.0.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.code.gson:gson:2.10.1")
    implementation("androidx.webkit:webkit:1.12.0")
    implementation("net.java.dev.jna:jna:5.13.0@aar")
    implementation("com.alphacephei:vosk-android:0.3.75@aar")
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    kapt("androidx.room:room-compiler:2.6.1")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")

    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.1.2")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.3.0")
}
