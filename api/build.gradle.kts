// The brain ↔ strategist contract (docs/architecture.md §7.5): SituationReport and Plan as plain
// Java records plus the JSON schema handed to the model. Depends on nothing but Jackson — no engine
// types cross this boundary (docs/implementation-plan.md §2).
dependencies {
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    implementation("com.fasterxml.jackson.datatype:jackson-datatype-jdk8:2.23.1")
}
