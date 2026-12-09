plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val appId = providers.gradleProperty("APP_ID").orElse("dev.pocketforge.generated").get()

android {
    namespace = "dev.pocketforge.shell"
    compileSdk = 35

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    defaultConfig {
        applicationId = appId
        minSdk = 23
        targetSdk = 35
        // 版本号每次构建自动递增（用 GitHub Actions 的运行编号），
        // 这样以后新 APK 的 versionCode 一定比已装的大，才能覆盖安装。
        // 不传 VERSION_CODE 时默认 1。
        versionCode = providers.gradleProperty("VERSION_CODE").orElse("1").get().toInt()
        versionName = providers.gradleProperty("VERSION_NAME").orElse("1.0.0").get()
    }

    // 固定签名：用仓库里 android/debug.keystore 给 debug 包签名，
    // 每台构建机都用同一把钥匙，以后新 APK 才能直接覆盖安装旧的。
    // 注意：这个 keystore 是公开放在仓库里的，只求覆盖安装方便，
    // 不要拿它去上架应用商店或签需要保密的正式包。
    signingConfigs {
        getByName("debug") {
            storeFile = file("../debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
            storeType = "PKCS12"
        }
    }

    buildTypes {
        getByName("debug") {
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
}
