// Tests only: proves the brain's wire codec agrees with the server's (docs/implementation-plan.md
// A1.8). This is the single place the server build is on a classpath in this repository.
dependencies {
    testImplementation(project(":brain"))
    testImplementation("sc-boardgame:engine")
    testImplementation("sc-boardgame:server")
    testImplementation("org.pcollections:pcollections:4.0.2")
    testImplementation("com.fasterxml.jackson.core:jackson-databind:2.22.1")
    testImplementation(testFixtures(project(":brain")))
}

dependencies {
    // The end-to-end test drives brain-app's SeatClient against the real server in process.
    testImplementation(project(":brain-app"))
    testImplementation(project(":playbook"))
}
