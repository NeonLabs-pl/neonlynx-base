plugins {
    id("clipra.android.library")
    id("clipra.hilt")
    id("org.jetbrains.kotlin.plugin.serialization")
}

android {
    namespace = "tech.idct.clipra.core.engine"
    // Robolectric's JVM tests (#287).
    testOptions.unitTests.isIncludeAndroidResources = true
    // The clips with edit lists (#437), which the JVM's and the instrumented tests both read.
    sourceSets["test"].resources.srcDir("src/androidTest/assets/golden/edits")
}

dependencies {
    api(project(":core:model"))
    implementation(project(":core:fonts"))
    api(project(":core:audio"))
    implementation(project(":core:models"))
    api(project(":ml:voice"))
    implementation(project(":ml:whisper"))
    implementation(project(":ml:translate"))
    implementation(project(":ml:vision"))
    // A finished export is kept in the Saved screen's saved state (#433).
    implementation(libs.kotlinx.serialization.json)
    api(libs.androidx.media3.common)
    api(libs.androidx.media3.effect)
    api(libs.androidx.media3.exoplayer)
    api(libs.androidx.media3.transformer)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.hilt.work)
    ksp(libs.androidx.hilt.compiler)

    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
