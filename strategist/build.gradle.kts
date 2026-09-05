// The strategist library (docs/architecture.md §7.1): the Strategist port and its adapters, the
// context builder with the generated static prefix and the knowledge base, the plan cache, the
// scheduler, the contingency and surprise evaluation, the brain-side Hard seat. Depends on brain,
// playbook and the api; the Anthropic SDK is used only by ClaudeStrategist.
plugins {
    `java-test-fixtures`
}

dependencies {
    implementation(project(":api"))
    implementation(project(":brain"))
    implementation(project(":playbook"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:4.0.2")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.22.1")
    // docs/architecture.md §5.6.1: the official Anthropic Java SDK, pinned.
    implementation("com.anthropic:anthropic-java:2.34.0")
    testImplementation(testFixtures(project(":brain")))
    testFixturesImplementation(project(":api"))
}

// docs/architecture.md §5.6.2: the rules digest is generated from the engine's docs/rules.md, found
// as a sibling checkout the same way settings.gradle.kts finds the engine. Copied into the
// module's resources at build time so the digest is a pure function of a versioned text.
val engineDir = generateSequence(rootDir) { it.parentFile }
    .map { File(it, "rulesEngine") }
    .first { File(it, "settings.gradle.kts").exists() }

val copyRules by tasks.registering(Copy::class) {
    from(File(engineDir, "docs/rules.md"))
    into(layout.buildDirectory.dir("generated-resources/rules"))
}

sourceSets {
    main {
        resources.srcDir(copyRules.map { it.destinationDir })
    }
}

// Writes the rendered prompt for a real Planning position to build/prompt-sample.txt and prints
// the tier sizes — the way to eyeball what the model is actually given.
tasks.register<JavaExec>("promptSample") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "ai.strategist.context.PromptSizeProbe"
    args(layout.buildDirectory.file("prompt-sample.txt").get().asFile.path)
}
