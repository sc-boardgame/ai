// The arena: bot vs bot in process, no server (docs/architecture.md D7).
plugins {
    application
}

application {
    mainClass = "ai.sim.ArenaMain"
}

dependencies {
    implementation(project(":brain"))
    implementation(project(":playbook"))
    implementation(project(":tactician"))
    implementation(project(":strategist"))
    testImplementation(testFixtures(project(":strategist")))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:4.0.2")
    // Position tests are JSON files.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.22.1")
    testImplementation(testFixtures(project(":brain")))
}
