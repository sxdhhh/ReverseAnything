plugins {
    alias(libs.plugins.android.application) apply false
    // kotlin.android 在 AGP 9 下不再需要（内置）。见 app/build.gradle.kts 的说明。
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.kotlin.serialization) apply false
    alias(libs.plugins.kotlin.parcelize) apply false
}
