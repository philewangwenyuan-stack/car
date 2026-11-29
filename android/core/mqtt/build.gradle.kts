plugins {
    alias(libs.plugins.coolmall.android.library)
    alias(libs.plugins.coolmall.hilt)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.sinelynx.bricktransporter.core.mqtt"

    productFlavors {
        named("dev") {
            buildConfigField("Boolean", "MQTT_ENABLED", "true")
            buildConfigField("String", "MQTT_HOST", "\"14.18.91.10\"")
            buildConfigField("int", "MQTT_PORT", "1883")
            buildConfigField("String", "MQTT_USERNAME", "\"3QS3U8AEEBALU0HMRLUH0M4V\"")
            buildConfigField("String", "MQTT_PASSWORD", "\"9DF087FC61510D1BACF60B974174882DD36A07FB\"")
            buildConfigField("Boolean", "MQTT_SSL", "false")
            buildConfigField("String", "MQTT_PRODUCT_CODE", "\"002\"")
        }
        named("prod") {
            buildConfigField("Boolean", "MQTT_ENABLED", "true")
            buildConfigField("String", "MQTT_HOST", "\"14.18.91.10\"")
            buildConfigField("int", "MQTT_PORT", "1883")
            buildConfigField("String", "MQTT_USERNAME", "\"3QS3U8AEEBALU0HMRLUH0M4V\"")
            buildConfigField("String", "MQTT_PASSWORD", "\"9DF087FC61510D1BACF60B974174882DD36A07FB\"")
            buildConfigField("Boolean", "MQTT_SSL", "false")
            buildConfigField("String", "MQTT_PRODUCT_CODE", "\"002\"")
        }
    }
}

dependencies {
    implementation(projects.core.common)
    implementation(projects.core.data)
    implementation(projects.core.database)
    implementation(projects.core.model)
    implementation(projects.core.util)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.eclipse.paho.mqttv3.client)
    testImplementation("org.mockito:mockito-core:5.11.0")
}
