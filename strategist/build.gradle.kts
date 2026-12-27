// The strategist library (docs/architecture.md §7.1): the Strategist port and its adapters, the
// context builder with the generated static prefix and the knowledge base, the plan cache, the
// scheduler, the contingency and surprise evaluation, the brain-side Hard seat. Depends on brain,
// playbook and the api; the provider SDKs are used only by the transports of ai.strategist.llm.
plugins {
    `java-library`
    `java-test-fixtures`
}

dependencies {
    api(project(":api"))
    api(project(":brain"))
    implementation(project(":playbook"))
    implementation(project(":tactician"))
    implementation("sc-boardgame:engine")
    implementation("org.pcollections:pcollections:5.0.0")
    implementation("com.fasterxml.jackson.core:jackson-databind:2.23.1")
    // docs/architecture.md §5.6.1: the official Java SDKs, pinned.
    implementation("com.anthropic:anthropic-java:3.27.0")
    implementation("com.openai:openai-java:5.12.1")
    testImplementation(testFixtures(project(":brain")))
    testFixturesImplementation(project(":api"))
}

// docs/architecture.md §5.6.2: the rules digest is generated from the engine's docs/rules.md, found
// as a sibling checkout the same way settings.gradle.kts finds the engine. Copied into the
// module's resources at build time so the digest is a pure function of a versioned text.
val engineDir = generateSequence(rootDir) { it.parentFile }
    .map { File(it, "rulesEngine") }
    .first { File(it, "settings.gradle.kts").exists() }

val rulesFile = File(engineDir, "docs/rules.md")

val copyRules by tasks.registering(Copy::class) {
    from(rulesFile)
    into(layout.buildDirectory.dir("generated-resources/rules"))
}

sourceSets {
    main {
        resources.srcDir(copyRules.map { it.destinationDir })
    }
}

// The rules digest must actually be IN the jar, and checking the copy's input is not enough: a
// `Copy` whose source is missing is NO-SOURCE, so Gradle skips the task outright and any
// `doFirst` on it with it. The resource is then simply absent and `KnowledgeBase.rulesMarkdown()`
// throws `missing resource /rules.md` at the first prompt — in a running game, not in a build.
//
// That is not hypothetical. The brain image shipped exactly that way, because
// `brain-app/Dockerfile.dockerignore` excluded `rulesEngine/docs/` and nothing here objected.
tasks.named<ProcessResources>("processResources") {
    doLast {
        val digest = File(destinationDir, "rules.md")
        if (!digest.isFile || digest.length() == 0L) {
            error(
                "the rules digest did not reach the resources: expected ${digest.path}, generated " +
                    "from ${rulesFile.path}. Without it the strategist throws at its first prompt.",
            )
        }
    }
}

// Writes the rendered prompt for a real Planning position to build/prompt-sample.txt and prints
// the tier sizes — the way to eyeball what the model is actually given.
tasks.register<JavaExec>("promptSample") {
    classpath = sourceSets["test"].runtimeClasspath
    mainClass = "ai.strategist.context.PromptSizeProbe"
    args(layout.buildDirectory.file("prompt-sample.txt").get().asFile.path)
}
