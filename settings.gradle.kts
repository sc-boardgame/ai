rootProject.name = "sc-board-game-ai"

// --- Engine linkage -----------------------------------------------------------------------
//
// The brain embeds rulesEngine as a library (docs/architecture.md D2, §7.1). The engine is not
// published, so — exactly like server/settings.gradle.kts — it is found as a sibling checkout by
// walking up from this project's root for an ancestor that contains `rulesEngine/settings.gradle.kts`
// (works from the plain sibling layout and from worktrees nested under ai/), and included as a
// composite build with the fabricated coordinate "sc-boardgame:engine" substituted onto it.
// `.engine-ref` names the engine revision CI checks out beside this repo.
val engineDir = generateSequence(rootDir) { it.parentFile }
    .map { java.io.File(it, "rulesEngine") }
    .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }
    ?: error(
        "rulesEngine not found in any ancestor of $rootDir. Expected a sibling checkout, e.g. " +
            "sc-boardgame/{ai,rulesEngine}."
    )

includeBuild(engineDir) {
    dependencySubstitution {
        substitute(module("sc-boardgame:engine")).using(project(":"))
    }
}

// The server is included only for the wire-contract tests (docs/implementation-plan.md A1.8): the
// brain must never depend on it at runtime. Optional — the module is skipped when no sibling
// `server` checkout exists.
val serverDir = generateSequence(rootDir) { it.parentFile }
    .map { java.io.File(it, "server") }
    .firstOrNull { java.io.File(it, "settings.gradle.kts").exists() }

if (serverDir != null) {
    includeBuild(serverDir) {
        dependencySubstitution {
            substitute(module("sc-boardgame:server")).using(project(":"))
        }
    }
    include("wire-contract")
}

include("api", "brain", "playbook", "tactician", "strategist", "strategist-app", "sim", "brain-app")
