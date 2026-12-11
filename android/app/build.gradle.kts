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

    // 正式签名：私钥不在仓库里，只存在 GitHub Secrets（ANDROID_KEYSTORE_BASE64 + KEYSTORE_PASSWORD），
    // 构建时工作流把它解码成 android/app/release.keystore。2026-12-11 之前用的是公开放在仓库里的
    // android/debug.keystore，任何人都能拿它签同包名的包、冒充覆盖安装，所以换掉了。
    // 注意：换钥匙后签名变了，所有已装旧签名的用户必须先卸载再装新包一次，强制更新跨不过这个坎；
    // 这把新钥匙和密码一定要备份好，丢了以后就再也没法覆盖安装，只能再换钥匙、再卸载重装一次。
    signingConfigs {
        create("release") {
            storeFile = file("release.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD")
            keyAlias = "pocketforge"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")
            storeType = "PKCS12"
        }
    }

    buildTypes {
        getByName("debug") {
            // CI 里有钥匙就用正式钥匙签名（签名稳定、可覆盖安装）；
            // 本地构建没有钥匙时不指定，用 Gradle 默认的 debug 签名。
            if (System.getenv("KEYSTORE_PASSWORD") != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    buildFeatures { buildConfig = true }
}

dependencies {
    implementation("androidx.core:core:1.13.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.drawerlayout:drawerlayout:1.2.0")
}
