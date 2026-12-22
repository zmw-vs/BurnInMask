import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.burninmask"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.burninmask"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        // 编译期写入构建时间，运行时只读字符串资源，不产生任何额外开销
        val stamp = ZonedDateTime.now(ZoneId.of("Asia/Shanghai"))
            .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))
        resValue("string", "build_time", "$stamp (UTC+8)")
    }

    // 用 debug 密钥给 release 签名，保证可直接安装、覆盖旧版不丢数据
    signingConfigs {
        create("release") {
            storeFile = file("${System.getProperty("user.home")}/.android/debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true          // R8 剔除未用代码
            isShrinkResources = true        // 剔除未用资源
            isDebuggable = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            // debug 也开压缩，避免体积膨胀
            isMinifyEnabled = true
            isShrinkResources = true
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
    // 不显式声明 kotlin-stdlib：Kotlin 插件自动引入，避免重复/冗余
}
