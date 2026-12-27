import java.io.FileInputStream
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.yuguang.lumo"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.yuguang.lumo"
        minSdk = 24
        targetSdk = 37
        versionCode = 7
        versionName = "1.5.1"
        // Public endpoint only. Never bundle a device token or server credential.
        val accounts = providers.gradleProperty("LUMO_ACCOUNT_ORIGIN").orNull.orEmpty().trimEnd('/')
        require(accounts.isEmpty() || accounts.matches(Regex("https://[A-Za-z0-9.-]+(:[0-9]{1,5})?")))
        buildConfigField("String", "ACCOUNT_ORIGIN", "\"$accounts\"")

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // Upload signing must be created before the build types reference it.
    // With no material, ordinary builds keep the stock debug key and an unsigned Release.
    // Strict modes refuse to fall back to another certificate or an unsigned artifact.
    val signingMode = providers.gradleProperty("lumoSigning").orElse("auto").get()
    require(signingMode in setOf("auto", "release", "shared")) {
        "Invalid lumoSigning. Choose auto, release or shared."
    }
    val signingProps = Properties()
    val localProps = rootProject.file("local.properties")
    if (localProps.isFile) FileInputStream(localProps).use { signingProps.load(it) }
    fun signingValue(key: String): String? =
        signingProps.getProperty(key)?.takeIf { it.isNotBlank() }
            ?: System.getenv(key)?.takeIf { it.isNotBlank() }

    val uploadStorePath = signingValue("RELEASE_STORE_FILE")
    val uploadStorePassword = signingValue("RELEASE_STORE_PASSWORD")
    val uploadAlias = signingValue("RELEASE_KEY_ALIAS")
    val uploadKeyPassword = signingValue("RELEASE_KEY_PASSWORD")
    val hasSigningInputs = listOf(uploadStorePath, uploadStorePassword, uploadAlias, uploadKeyPassword)
        .any { it != null }
    val uploadSigning = if (hasSigningInputs || signingMode != "auto") {
        require(uploadStorePath != null && uploadStorePassword != null &&
            uploadAlias != null && uploadKeyPassword != null) {
            "Lumo upload signing is incomplete. Configure RELEASE_STORE_FILE, RELEASE_STORE_PASSWORD, " +
                "RELEASE_KEY_ALIAS and RELEASE_KEY_PASSWORD outside the repository."
        }
        val store = rootProject.file(uploadStorePath)
        require(store.isFile) { "Lumo signing failed: RELEASE_STORE_FILE is not a file." }
        signingConfigs.create("release") {
            storeFile = store
            storePassword = uploadStorePassword
            keyAlias = uploadAlias
            keyPassword = uploadKeyPassword
        }
    } else null

    buildTypes {
        release {
            optimization {
                enable = true
                packageScope = setOf("androidx.**", "kotlin.**", "kotlinx.**")
            }
            signingConfig = uploadSigning
        }
        if (signingMode == "shared") {
            // Explicit, local opt-in. This does not change debuggability or the app ID.
            getByName("debug").signingConfig = requireNotNull(uploadSigning)
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // 版本号展示用 BuildConfig.VERSION_NAME，避免设置页写死的字符串再次过期。
        buildConfig = true
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

ksp {
    // Room 的 schema 输出目录，配合 exportSchema = true 做迁移校验。
    arg("room.schemaLocation", "$projectDir/schemas")
}

// MigrationTestHelper 从 assets 读取导出的 schema；测试变体也要声明这份目录。
android {
    sourceSets {
        getByName("androidTest").assets.srcDir("$projectDir/schemas")
    }
}

dependencies {
    implementation("com.android.billingclient:billing:9.2.1")
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    ksp(libs.kotlin.metadata.jvm)

    implementation(libs.okhttp)
    implementation(libs.okhttp.logging)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.security.crypto)
    implementation(libs.coil.compose)

    // Compose 工具链只在调试包用：Preview 与 Layout Inspector 需要它，
    // release 里带上只是白增体积（原先在 toml 里声明了却没接线）。
    debugImplementation(libs.androidx.compose.ui.tooling)
    implementation(libs.androidx.compose.ui.tooling.preview)

    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    // 迁移测试用 MigrationTestHelper 校验 schema 与数据，而不是手写建库 SQL。
    androidTestImplementation(libs.androidx.room.testing)
}
