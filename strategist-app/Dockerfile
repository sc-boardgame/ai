# ---- build stage -------------------------------------------------------------
# The strategist container (docs/architecture.md §7.2, §7.5; deploy/README.md).
#
# `strategist-app` is a Gradle `application` module with main class `ai.strategist.app.Main`
# serving the §7.5 API (`POST /v1/situations`, `GET /v1/plans/wait`, `GET /v1/plans/latest`,
# `GET /healthz`, `GET /metrics`) on port 8090. Built exactly as brain-app/Dockerfile builds the
# brain, and published beside it by .gitea/workflows/build-publish.yml, so one `ai` release is one
# pair of images sharing a tag — which is what lets charts/sc-ai-bot default both to
# `.Chart.AppVersion`.
#
# Same build context as the brain image — the PARENT directory holding `ai/` and `rulesEngine/`:
#   docker build -f ai/strategist-app/Dockerfile .
FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace

COPY ai/gradlew                    ai/gradlew
COPY ai/gradle                     ai/gradle
COPY ai/settings.gradle.kts        ai/build.gradle.kts   ai/gradle.properties   ai/
COPY rulesEngine/gradlew             rulesEngine/gradlew
COPY rulesEngine/gradle              rulesEngine/gradle
COPY rulesEngine/settings.gradle.kts rulesEngine/build.gradle.kts rulesEngine/gradle.properties rulesEngine/

# The strategist depends on `brain` (the situation report's rendered board and candidates come
# from there), `playbook`, `tactician` and `api` (the SituationReport/Plan schemas) — everything but sim.
# Copy every module's sources rather than enumerate build scripts: the module set is Track S's.
COPY rulesEngine/src rulesEngine/src
COPY rulesEngine/docs/rules.md rulesEngine/docs/rules.md
COPY ai/ ai/

RUN cd ai && ./gradlew --no-daemon :strategist-app:installDist -x test

# ---- runtime stage -----------------------------------------------------------
FROM eclipse-temurin:25-jre AS runtime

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
# Environment the chart sets (charts/sc-ai-bot, the `strategist` container of a seat with a key) —
# these are `ai.strategist.app.Main`'s own names, not chart names:
#   SC_STRATEGIST_PORT  8090 (the brain reaches it as http://localhost:8090)
#   SC_STRATEGIST_MODE  anthropic | openai | gemini | recorded | null  (strategist.mode)
#   SC_SEAT, SC_GAME_ID the seat this strategist plans for, and its game
#   SC_TOKEN_CAP        tokens for this seat's whole game  (strategist.tokenCap)
#   SC_MODEL_DEEP, SC_MODEL_REPAIR
#                       per-call-kind model overrides     (strategist.models)
#   ANTHROPIC_API_KEY, OPENAI_API_KEY or GEMINI_API_KEY
#                       the provider's, from the Secret named by strategist.llm.existingSecret — a per-seat one
#                       the manager mints from the owner's key, or a shared one; never a value
ENV SC_STRATEGIST_PORT=8090 \
    JAVA_OPTS="-XX:+UseSerialGC -XX:MaxRAMPercentage=50 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

ENTRYPOINT ["/opt/scboardgame/bin/strategist-app"]
