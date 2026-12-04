plugins {
    id("whitewallet.jvm-library")
}

dependencies {
    // Routes, Route and RouteRefused: TorRoutes is the client's way to Tor.
    api(project(":protocol:lnurlcash-client"))
    // Reachability: what the wallet asks about reaching its mints, answered here (TorReach).
    api(project(":core:wallet"))
    // TorStatus and TorNote, as the screens show them.
    api(project(":core:model"))
    testImplementation(libs.kotlinx.coroutines.test)
}
