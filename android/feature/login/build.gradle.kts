plugins {
    alias(libs.plugins.coolmall.android.feature)
}
android {
    namespace = "com.sinelynx.bricktransporter.feature.login"
}
dependencies {
    implementation(projects.feature.common)
    implementation(projects.core.ui)
    implementation(projects.core.designsystem)
    implementation(projects.core.network)
    implementation(projects.core.datastore)
}
