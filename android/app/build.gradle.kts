plugins {
    alias(libs.plugins.coolmall.android.application.compose)
    alias(libs.plugins.coolmall.hilt)
}

android {
    defaultConfig {
        minSdk = 26
        versionCode = 3
        versionName = "0.0.11-stability"

        // 仅包括中文和英文必要的语言资源
        androidResources {
            localeFilters += listOf("zh", "en")
        }
    }

    // ABI 分包配置 - 一次性打包多个架构版本
    splits {
        abi {
            // 启用 ABI 分包
            isEnable = true
            // 重置默认列表
            reset()
            // 包含的架构：32位和64位 ARM
            include("armeabi-v7a", "arm64-v8a")
            // 是否生成通用 APK（包含所有架构）
            // 设置为 true 会额外生成一个包含所有架构的 APK
            isUniversalApk = true
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".relocalization"
        }
    }
}

dependencies {
    implementation(projects.core.data)
    implementation(projects.core.mqtt)
    implementation(projects.navigation)
    implementation(projects.core.designsystem)
    implementation(projects.core.network)
    
    implementation(libs.androidx.appcompat)

    // 测试依赖
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(projects.feature.common)
    implementation(projects.feature.main)
    implementation(projects.feature.map)
    implementation(projects.feature.login)
    implementation(projects.feature.task)
}
