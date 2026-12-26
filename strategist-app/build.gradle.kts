// The strategist container (docs/architecture.md §7.1, §7.5): the pod-internal HTTP API on the
// JDK's com.sun.net.httpserver, the scheduler, the adapters chosen from the environment.
plugins {
    application
}

application {
    mainClass = "ai.strategist.app.Main"
}

dependencies {
    implementation(project(":api"))
    implementation(project(":strategist"))
    implementation(project(":brain"))
    implementation("sc-boardgame:engine")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    testImplementation(testFixtures(project(":strategist")))
}
