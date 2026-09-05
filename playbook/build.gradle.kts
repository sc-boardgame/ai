// Named plays as data, the compiler to order placements, the reflex order planner.
plugins {
    `java-library`
}

dependencies {
    implementation(project(":brain"))
    // PlanAwareOrderPlanner reads the strategist's RoundPlan (docs/architecture.md §5.13).
    api(project(":api"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:4.0.2")
    testImplementation(testFixtures(project(":brain")))
}
