import org.gradle.api.GradleException
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val localProps = Properties().apply {
    val localPropsFile = rootProject.file("local.properties")
    if (localPropsFile.isFile) {
        localPropsFile.inputStream().use(::load)
    }
}

fun resolveSigningProperty(envName: String, localPropName: String): String? =
    System.getenv(envName)?.trim()?.takeIf { it.isNotEmpty() }
        ?: localProps.getProperty(localPropName)?.trim()?.takeIf { it.isNotEmpty() }

val releaseStoreFilePath = resolveSigningProperty("RELEASE_STORE_FILE", "release.storeFile")
val releaseStorePassword = resolveSigningProperty("RELEASE_STORE_PASSWORD", "release.storePassword")
val releaseKeyAlias = resolveSigningProperty("RELEASE_KEY_ALIAS", "release.keyAlias")
val releaseKeyPassword = resolveSigningProperty("RELEASE_KEY_PASSWORD", "release.keyPassword")

val signingProps = mapOf(
    "RELEASE_STORE_FILE / release.storeFile" to releaseStoreFilePath,
    "RELEASE_STORE_PASSWORD / release.storePassword" to releaseStorePassword,
    "RELEASE_KEY_ALIAS / release.keyAlias" to releaseKeyAlias,
    "RELEASE_KEY_PASSWORD / release.keyPassword" to releaseKeyPassword,
)
val configuredSigningProps = signingProps.filterValues { !it.isNullOrBlank() }
val missingSigningProps = signingProps.filterValues { it.isNullOrBlank() }.keys

if (configuredSigningProps.isNotEmpty() && missingSigningProps.isNotEmpty()) {
    throw GradleException(
        "Incomplete release signing configuration. Missing: ${missingSigningProps.joinToString(", ")}"
    )
}

val releaseStoreFile: File? = releaseStoreFilePath?.let { path ->
    val candidate = File(path)
    val resolved = if (candidate.isAbsolute) candidate else rootProject.file(path)
    if (!resolved.isFile) {
        throw GradleException("Configured release keystore file does not exist: ${resolved.absolutePath}")
    }
    resolved
}

val hasReleaseSigning = releaseStoreFile != null &&
    !releaseStorePassword.isNullOrBlank() &&
    !releaseKeyAlias.isNullOrBlank() &&
    !releaseKeyPassword.isNullOrBlank()

android {
    namespace = "com.mobileagent.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.mobileagent.app"
        minSdk = 30
        targetSdk = 35
        versionCode = 10
        versionName = "0.3.0"
    }

    if (hasReleaseSigning) {
        signingConfigs {
            create("release") {
                storeFile = releaseStoreFile
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = false
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            excludes += "/META-INF/INDEX.LIST"
            excludes += "/META-INF/io.netty.versions.properties"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform(libs.kotlin.bom))
    implementation(project(":core:model"))
    implementation(project(":core:llm"))
    implementation(project(":core:mcp"))
    implementation(project(":core:safety"))
    implementation(project(":core:agent"))
    implementation(project(":core:data"))
    implementation(project(":automation"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    runtimeOnly(libs.slf4j.nop)

    implementation(libs.koin.core)
    implementation(libs.koin.android)
    implementation(libs.koin.androidx.compose)

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test.junit)
    testImplementation(libs.kotlinx.coroutines.test)
}
