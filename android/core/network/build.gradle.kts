import java.util.Properties

plugins {
    alias(libs.plugins.coolmall.android.library)
    alias(libs.plugins.coolmall.hilt)
}

val localProperties = Properties().apply {
    val localPropertiesFile = rootProject.file("local.properties")
    if (localPropertiesFile.exists()) {
        localPropertiesFile.inputStream().use(::load)
    }
}

fun String.asBuildConfigString(): String =
    "\"${replace("\\", "\\\\").replace("\"", "\\\"")}\""

android {
    namespace = "com.sinelynx.bricktransporter.core.network"

    defaultConfig {
        val elevatorBaseUrl = localProperties.getProperty(
            "ELEVATOR_BASE_URL",
            "https://cloud.dev.pkpm.cn/",
        )

        buildConfigField("String", "ELEVATOR_BASE_URL", elevatorBaseUrl.asBuildConfigString())
    }
}
dependencies {
    // 引入 model 模块
    implementation(projects.core.model)
    implementation(projects.core.datastore)
    implementation(projects.core.util)

    // 网络相关
    api(libs.kotlinx.serialization.json)
    api(libs.okhttp3)
    api(libs.retrofit)
    implementation(libs.retrofit2.kotlinx.serialization.converter)
    api(libs.okhttp.logging)
//    implementation(libs.timber)

    // 通过OkHttp的拦截器机制
    // 实现在应用通知栏显示网络请求功能
    // https://github.com/ChuckerTeam/chucker
    // debug 下的依赖
    debugImplementation(libs.chucker)
    // prod 下的空依赖
    releaseImplementation(libs.chucker.no.op)
}
