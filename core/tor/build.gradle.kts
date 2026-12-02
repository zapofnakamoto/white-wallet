plugins {
    id("whitewallet.jvm-library")
}

dependencies {
    // Routes, Route and RouteRefused: TorRoutes is the client's way to Tor.
    api(project(":protocol:lnurlcash-client"))
    testImplementation(libs.kotlinx.coroutines.test)
}
