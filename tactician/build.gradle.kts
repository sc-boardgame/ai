// The tactician: determinizer, rollouts on the embedded engine, macro-action search
// (docs/architecture.md §5.4).
dependencies {
    implementation(project(":brain"))
    implementation(project(":playbook"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:5.0.0")
    testImplementation(testFixtures(project(":brain")))
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
}
