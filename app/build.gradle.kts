import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun lp(key: String, def: String = "") = localProps.getProperty(key) ?: def

android {
    namespace = "com.tripreel.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.tripreel.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // 个人构建预填（值在 local.properties，gitignore 永不入库；发给别人前清空即可）
        buildConfigField("String", "AMAP_WEB_KEY", "\"${lp("amap_web_key")}\"")
        buildConfigField("String", "CUSTOM_BASE_URL", "\"${lp("custom_base_url")}\"")
        buildConfigField("String", "CUSTOM_MODEL", "\"${lp("custom_model")}\"")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        // 个人正式签名：keystore 与口令在 local.properties（gitignore），文件不存在则 release 保持未签名
        create("personal") {
            val sf = lp("release_store_file")
            if (sf.isNotBlank() && file(sf).exists()) {
                storeFile = file(sf)
                storePassword = lp("release_store_password")
                keyAlias = lp("release_key_alias", "tripreel")
                keyPassword = lp("release_key_password")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 手机全是 ARM：砍掉 x86/x86_64 原生库（MapLibre/OkHttp 压缩后仍占大头）
            ndk {
                abiFilters += listOf("armeabi-v7a", "arm64-v8a")
            }
            signingConfigs.findByName("personal")?.storeFile?.let { signingConfig = signingConfigs.getByName("personal") }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:data"))
    implementation(project(":core:domain"))
    implementation(project(":core:ai"))
    implementation(project(":core:amap"))
    implementation(project(":core:media"))
    implementation(project(":core:film"))
    implementation(project(":core:web"))
    implementation(project(":feature:map"))
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    implementation(platform("androidx.compose:compose-bom:2024.09.03"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("sh.calvin.reorderable:reorderable:2.3.2")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")

    androidTestImplementation("junit:junit:4.13.2")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:core:1.5.0")
    androidTestImplementation("androidx.test:runner:1.5.2")
}
