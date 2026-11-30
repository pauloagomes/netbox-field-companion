// Pure Kotlin: data contract, models and the sample repository.
// Kept free of Android so its unit tests run on any JVM (including ARM build hosts).
plugins {
    alias(libs.plugins.kotlin.jvm)
    // Shares LocalStoreContractTest with app/src/androidTest (built into Gradle, no new dependency).
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testFixturesApi(libs.junit)
    testFixturesApi(libs.kotlinx.coroutines.test)
}
