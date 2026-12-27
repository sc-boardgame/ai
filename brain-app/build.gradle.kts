// The brain container: HTTP/SSE seat client, configuration from the environment, health.
plugins {
    application
}

application {
    mainClass = "ai.app.Main"
}

dependencies {
    implementation(project(":brain"))
    implementation(project(":playbook"))
    implementation(project(":tactician"))
    implementation(project(":sim"))
    implementation(project(":strategist"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:5.0.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    testImplementation(testFixtures(project(":brain")))
}
