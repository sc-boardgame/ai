# ---- build stage -------------------------------------------------------------
# The brain container (docs/architecture.md §7.2, deploy/README.md).
#
# Build context is the PARENT directory containing both `ai/` and `rulesEngine/`:
#   docker build -f ai/brain-app/Dockerfile .      # run from sc-boardgame/, NOT from sc-boardgame/ai/
# ai/settings.gradle.kts locates the engine by walking UP from its own project root looking for an
# ancestor containing rulesEngine/settings.gradle.kts — the same trick as server/settings.gradle.kts,
# and the same reason server/Dockerfile is built from the parent directory. A build whose context is
# `ai/` alone fails at Gradle configuration time before compiling a line.
#
# A sibling `server/` checkout is deliberately NOT part of the context: settings.gradle.kts only
# includes the `wire-contract` test module when one exists, and the image needs neither.
#
# Context-trimming is `Dockerfile.dockerignore` next to this file (BuildKit's per-Dockerfile ignore
# file); CI copies it to the context root for kaniko, which only reads a root `.dockerignore`.
FROM eclipse-temurin:24-jdk AS build
WORKDIR /workspace

# Wrapper + build scripts first, so dependency resolution caches independently of sources.
#
# **Every module `brain-app` reaches, directly or not.** It pulls in `strategist` for the Hard tier
# (`HardTier` is the only thing that dials SC_STRATEGIST_URL) and `api` through `playbook`, which
# re-exports it — `api(project(":api"))`, so `RoundPlan` and `Deviation` are on playbook's own
# compile classpath. A module missing from this list still *configures*, because
# settings.gradle.kts includes it either way; it fails later, at `installDist`, as "package
# RoundPlan does not exist", which reads like a source error rather than a missing COPY.
COPY ai/gradlew                     ai/gradlew
COPY ai/gradle                      ai/gradle
COPY ai/settings.gradle.kts         ai/build.gradle.kts   ai/gradle.properties   ai/
COPY ai/api/build.gradle.kts        ai/api/build.gradle.kts
COPY ai/brain/build.gradle.kts      ai/brain/build.gradle.kts
COPY ai/playbook/build.gradle.kts   ai/playbook/build.gradle.kts
COPY ai/tactician/build.gradle.kts  ai/tactician/build.gradle.kts
COPY ai/strategist/build.gradle.kts ai/strategist/build.gradle.kts
COPY ai/sim/build.gradle.kts        ai/sim/build.gradle.kts
COPY ai/brain-app/build.gradle.kts  ai/brain-app/build.gradle.kts
COPY rulesEngine/gradlew             rulesEngine/gradlew
COPY rulesEngine/gradle              rulesEngine/gradle
COPY rulesEngine/settings.gradle.kts rulesEngine/build.gradle.kts rulesEngine/gradle.properties rulesEngine/

# Warm the dependency cache. `--no-daemon` because a daemon in a build layer is pure overhead.
RUN cd ai && ./gradlew --no-daemon :brain-app:dependencies --configuration runtimeClasspath > /dev/null

COPY rulesEngine/src rulesEngine/src
# `strategist`'s build copies the engine's docs/rules.md into its resources (the §5.6.2 rules
# digest), so that one file travels too — Dockerfile.dockerignore re-includes it by name.
COPY rulesEngine/docs/rules.md rulesEngine/docs/rules.md
COPY ai/api           ai/api
COPY ai/brain         ai/brain
COPY ai/playbook      ai/playbook
COPY ai/tactician     ai/tactician
COPY ai/strategist    ai/strategist
COPY ai/sim           ai/sim
COPY ai/brain-app     ai/brain-app

# `installDist` (the `application` plugin) produces build/install/brain-app/{bin,lib}: a launcher
# script that honours JAVA_OPTS and BRAIN_APP_OPTS, plus every jar. Tests ran in CI already.
RUN cd ai && ./gradlew --no-daemon :brain-app:installDist -x test

# ---- runtime stage -----------------------------------------------------------
FROM eclipse-temurin:24-jre AS runtime

RUN groupadd --system --gid 10001 scbg \
 && useradd  --system --uid 10001 --gid scbg --create-home scbg

WORKDIR /opt/scboardgame
COPY --from=build /workspace/ai/brain-app/build/install/brain-app/ ./

# Deliberately no runAsUser pinned anywhere downstream: OpenShift's restricted-v2 SCC assigns an
# arbitrary UID, and the tree above is root-owned and world-readable, so any UID can run it.
USER scbg
EXPOSE 8080

# ── JVM sizing (docs/architecture.md §7.2 "JVM sizing") ──────────────────────────────────────
# One seat per JVM, mostly idle, bursting into the tactician's rollouts when a decision is due:
#   * SerialGC — the smallest footprint; a sub-second collection on a 384 Mi heap is nothing to a
#     turn-based game and the extra threads of G1 buy nothing at this size.
#   * MaxRAMPercentage=50 against the chart's 768 Mi limit gives a ~384 Mi heap (the 256–384 Mi
#     window of §7.2), leaving the other half to metaspace, threads and the code cache.
#   * The JVM sizes its thread pools from the cgroup CPU limit already (container support is on by
#     default); a limit of "2" reads as 2 processors, which is what the rollouts should use. Set
#     -XX:ActiveProcessorCount explicitly through the chart's `brain.javaOpts` only if the
#     limit and the wanted parallelism ever differ.
#   * ExitOnOutOfMemoryError so a leaking seat restarts instead of thrashing at the limit.
#   * The JDK's default CDS archive is on (-Xshare:auto). An application-level AppCDS archive would
#     need a training run against a game at image-build time; not worth it for a ~1 s startup.
ENV SC_HEALTH_PORT=8080 \
    SC_JOURNAL=/journal/decisions.jsonl \
    JAVA_OPTS="-XX:+UseSerialGC -XX:MaxRAMPercentage=50 -XX:InitialRAMPercentage=25 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

# No HEALTHCHECK and no curl: Kubernetes probes GET /healthz on SC_HEALTH_PORT directly
# (charts/sc-ai-bot's Deployment), and keeping curl out keeps the image at the JRE.
ENTRYPOINT ["/opt/scboardgame/bin/brain-app"]
