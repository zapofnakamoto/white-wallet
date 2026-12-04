plugins {
    id("whitewallet.android-application")
    id("whitewallet.android-compose")
    id("whitewallet.hilt")
}

android {
    namespace = "whitewallet.app"
    // kmp-tor's resource-exec-tor starts Tor from the app's native library directory: the libraries must be extracted on install.
    packaging.jniLibs.useLegacyPackaging = true
    // Screen tests on the JVM find the test activity in the merged manifest.
    testOptions.unitTests.isIncludeAndroidResources = true
    // The Android version Robolectric emulates, as in every module's tests.
    sourceSets.getByName("test").resources.directories.add(rootProject.file("build-logic/test-resources").path)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // Robolectric reaches into JDK internals for file descriptors.
    jvmArgs("--add-exports=java.base/jdk.internal.access=ALL-UNNAMED", "--add-opens=java.base/java.io=ALL-UNNAMED")
}

dependencies {
    implementation(project(":core:data"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:wallet"))
    implementation(project(":core:tor"))
    implementation(project(":feature:onboarding"))
    implementation(project(":feature:home"))
    implementation(project(":feature:notes"))
    implementation(project(":feature:receive"))
    implementation(project(":feature:claim"))
    implementation(project(":feature:send"))
    implementation(project(":feature:settings"))
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    // Whether the app is in the foreground: Tor keeps running while it is.
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    implementation(libs.androidx.work.runtime)
    // Tor built in: kmp-tor runs Tor as its own process, extracted with the native libraries on install (see packaging below).
    implementation(libs.kmp.tor.runtime)
    implementation(libs.kmp.tor.resource.exec)
    // Native secp256k1 for bitcoin-kmp on Android.
    runtimeOnly(libs.secp256k1.jni.android)

    // On the JVM: what the app hands to Android (the background sync), under Robolectric (JUnit 4, run by the vintage
    // engine).
    testImplementation(platform(libs.junit.bom))
    testImplementation(kotlin("test-junit"))
    testImplementation(libs.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.androidx.work.testing)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
    testRuntimeOnly(libs.junit.vintage.engine)
    testRuntimeOnly(libs.junit.platform.launcher)

    // On a device (./gradlew :app:connectedDebugAndroidTest): the native secp256k1 the app ships.
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.junit4)
    androidTestImplementation(project(":protocol:lnurlcash-core"))
    androidTestImplementation(libs.bitcoin.kmp)
}
