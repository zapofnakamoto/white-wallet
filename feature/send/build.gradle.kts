plugins {
    id("whitewallet.android-feature")
}

android {
    namespace = "whitewallet.feature.send"
}

dependencies {
    implementation(project(":core:scanner"))
    testImplementation(testFixtures(project(":core:wallet")))
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.okhttp)
}
