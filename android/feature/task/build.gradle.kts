plugins {
    alias(libs.plugins.coolmall.android.feature)
    alias(libs.plugins.coolmall.hilt)
}

android {
    namespace = "com.sinelynx.bricktransporter.feature.task"
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    implementation(projects.core.data)
    implementation(projects.core.database)
    implementation(projects.core.model)
    implementation(projects.core.tcp)
    implementation(projects.core.mqtt)
    implementation(projects.feature.common)
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    implementation(projects.navigation)
}
