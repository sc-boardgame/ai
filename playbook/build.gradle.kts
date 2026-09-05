// Named plays as data, the compiler to order placements, the reflex order planner.
dependencies {
    implementation(project(":brain"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:4.0.2")
    testImplementation(testFixtures(project(":brain")))
}
