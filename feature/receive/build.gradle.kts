plugins {
    id("whitewallet.android-feature")
}

android {
    namespace = "whitewallet.feature.receive"
}

dependencies {
    // The view model over a real Wallet (ReceiveTorTest).
    testImplementation(testFixtures(project(":core:wallet")))
    testImplementation(libs.kotlinx.coroutines.test)
    testRuntimeOnly(libs.secp256k1.jni.jvm)
}
