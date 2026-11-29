plugins {
    alias(libs.plugins.coolmall.android.feature)
}

android {
    namespace = "com.sinelynx.bricktransporter.feature.debug"
}

dependencies {
    implementation(projects.core.mqtt)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
