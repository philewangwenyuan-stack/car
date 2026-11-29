plugins {
    alias(libs.plugins.coolmall.android.feature)
}

android {
    namespace = "com.sinelynx.bricktransporter.feature.setting"
}

dependencies {
    implementation(projects.core.mqtt)
    implementation(projects.navigation)
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.bluetooth)
    // MQTT_DEBUG_MODE - 上线前移除独立调试模块依赖。
    implementation(projects.feature.debug)
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
}
