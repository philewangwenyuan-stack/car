plugins {
    alias(libs.plugins.coolmall.android.feature)
    alias(libs.plugins.coolmall.hilt)
}

android {
    namespace = "com.sinelynx.bricktransporter.feature.monitor"
}

dependencies {
    // Media3：common 模块为 implementation，此处显式引入以便 Compose 使用 PlayerView + RTSP
    implementation("androidx.media3:media3-exoplayer:1.2.1")
    implementation("androidx.media3:media3-ui:1.2.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.2.1")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(projects.core.data)
    implementation(projects.core.model)
    implementation(projects.feature.map)
    implementation(projects.feature.common)
    implementation(projects.core.sllink)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(projects.core.mqtt)
    implementation(projects.core.tcp)
    implementation(projects.navigation)
}
