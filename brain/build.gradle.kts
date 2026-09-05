// The brain: seat model, wire codec, router, reflex policies, belief model, evaluator, profiles,
// journal. Depends on the engine and nothing else (docs/implementation-plan.md §2).
plugins {
    `java-test-fixtures`
}

dependencies {
    implementation("sc-boardgame:engine")
    // The engine's public facade traffics in PVector/PSet/PMap directly.
    implementation("org.pcollections:pcollections:4.0.2")
    // The wire codec (brain/wire) reads and writes the server's JSON shapes.
    implementation("com.fasterxml.jackson.core:jackson-databind:2.22.1")
}

dependencies {
    // Shared test fixtures (hand-built views, scripted games) for playbook/sim/wire-contract tests.
    testFixturesImplementation("sc-boardgame:engine")
    testFixturesImplementation("org.pcollections:pcollections:4.0.2")
}
