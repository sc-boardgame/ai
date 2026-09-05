// The tactician: determinizer, rollouts on the embedded engine, macro-action search
// (docs/architecture.md §5.4).
dependencies {
    implementation(project(":brain"))
    implementation(project(":playbook"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:4.0.2")
    testImplementation(testFixtures(project(":brain")))
}
