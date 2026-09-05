# ---- build stage -------------------------------------------------------------
# The strategist container (docs/architecture.md §7.2, §7.5; deploy/README.md).
#
# WRITTEN AGAINST THE CONTRACT, AHEAD OF THE MODULE. Track S delivers `strategist-app` (S5): a
# Gradle `application` module with main class `ai.strategist.app.Main` serving the §7.5 API
# (`POST /v1/situations`, `GET /v1/plans/wait`, `GET /v1/plans/latest`, `GET /healthz`,
# `GET /metrics`) on port 8090. This file builds that module exactly as brain-app/Dockerfile builds
# the brain, so the image lands the moment settings.gradle.kts includes the module; until then the
# build fails at `:strategist-app:installDist` with "project not found", which is the intended
# signal (.github/workflows/images.yml skips this image while the module is absent).
#
# Same build context as the brain image — the PARENT directory holding `ai/` and `rulesEngine/`:
#   docker build -f ai/strategist-app/Dockerfile .
FROM eclipse-temurin:24-jdk AS build
WORKDIR /workspace

COPY ai/gradlew                    ai/gradlew
COPY ai/gradle                     ai/gradle
COPY ai/settings.gradle.kts        ai/build.gradle.kts   ai/gradle.properties   ai/
COPY rulesEngine/gradlew             rulesEngine/gradlew
COPY rulesEngine/gradle              rulesEngine/gradle
COPY rulesEngine/settings.gradle.kts rulesEngine/build.gradle.kts rulesEngine/gradle.properties rulesEngine/

# The strategist depends on `brain` (the situation report's rendered board and candidates come
# from there) and on `api` (the SituationReport/Plan schemas) — everything but sim/tactician.
# Copy every module's sources rather than enumerate build scripts: the module set is Track S's.
COPY rulesEngine/src rulesEngine/src
COPY ai/ ai/

RUN cd ai && ./gradlew --no-daemon :strategist-app:installDist -x test

# ---- runtime stage -----------------------------------------------------------
FROM eclipse-temurin:24-jre AS runtime

RUN groupadd --system --gid 10001 scbg \
 && useradd  --system --uid 10001 --gid scbg --create-home scbg

WORKDIR /opt/scboardgame
COPY --from=build /workspace/ai/strategist-app/build/install/strategist-app/ ./

USER scbg
EXPOSE 8090

# A mostly-idle HTTP server that spends its time waiting on the model provider: the chart caps it
# at 256 Mi, so a ~128 Mi heap. The knowledge base and static prompt prefix are baked into the
# jar's resources by the module, not mounted.
#
# Environment the chart sets (charts/sc-game-server, the bot Deployment's `strategist` container):
#   SC_STRATEGIST_PORT      8090 (the brain reaches it as http://localhost:8090)
#   SC_SEAT                 the seat this strategist plans for
#   SC_STRATEGIST_MODEL     e.g. claude-opus-5       (bots.llm.model)
#   SC_STRATEGIST_TOKEN_CAP per-game token cap       (bots.llm.perGameTokenCap)
#   ANTHROPIC_API_KEY       from the Secret named by bots.llm.existingSecret; never in a values file
ENV SC_STRATEGIST_PORT=8090 \
    JAVA_OPTS="-XX:+UseSerialGC -XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["/opt/scboardgame/bin/strategist-app"]
