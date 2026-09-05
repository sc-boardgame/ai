# Deploying the AI player

How the bots reach the cluster (docs/architecture.md §7.2, "one pod per AI seat"), what is
in this repository for it, and what lives in the two neighbours. The system description is in
[`../docs/system.md`](../docs/system.md) §15; the record of what was and was not validated is
[`../docs/plans/track-d-deployment.md`](../docs/plans/track-d-deployment.md).

```
 manager ──POST /api/sessions {seats:[…AI…]}──▶ Argo CD Application (valuesObject.bots)
                                                      │  chart sc-game-server ≥ 0.2.0
                                                      ▼
   sc-games namespace:   game-<id>-sc-game-server (Deployment + Service :7070)
                         game-<id>-bot-player2    (Deployment: brain [+ strategist])
                         game-<id>-bot-player3    (Deployment: brain)
                         game-<id>-bots           (NetworkPolicy: egress → game pod, DNS)
                         game-<id>-bots-llm       (NetworkPolicy: +443 for strategist pods)
```

## The images

| Image | Built from | Main class | Port | Env |
|---|---|---|---|---|
| `registry.example.com/sc-boardgame/ai-brain` | [`brain-app/Dockerfile`](../brain-app/Dockerfile) | `ai.app.Main` | 8080 (`/healthz`, `/metrics`) | `SC_BASE`, `SC_SEAT`, `SC_TOKEN` or `SCBG_SEAT_TOKENS`, `SC_TIER`, `SC_PROFILE`, `SC_SEED`, `SC_PACING`, `SC_JOURNAL`, `SC_HEALTH_PORT`, `SC_STRATEGIST_URL`, `JAVA_OPTS` |
| `registry.example.com/sc-boardgame/ai-strategist` | [`strategist-app/Dockerfile`](../strategist-app/Dockerfile) | `ai.strategist.app.Main` (Track S) | 8090 (`/v1/*`, `/healthz`, `/metrics`) | `SC_SEAT`, `SC_STRATEGIST_PORT`, `SC_STRATEGIST_MODEL`, `SC_STRATEGIST_TOKEN_CAP`, `ANTHROPIC_API_KEY` |

Both are multi-stage builds of the Gradle `installDist` output onto `eclipse-temurin:24-jre`,
running as UID 10001 with a root-owned, world-readable install tree (so OpenShift's arbitrary UID
works), exactly like `server/Dockerfile`. **The build context is the parent directory** holding
`ai/` and `rulesEngine/` side by side, because `settings.gradle.kts` finds the engine by walking up:

```sh
cd sc-boardgame/                      # the directory that contains ai/ and rulesEngine/
docker build -f ai/brain-app/Dockerfile      -t ai-brain:dev .
docker build -f ai/strategist-app/Dockerfile -t ai-strategist:dev .   # once Track S adds the module
```

`brain-app/Dockerfile.dockerignore` (BuildKit's per-Dockerfile ignore file) trims the context to
the two trees; CI copies it to the context root for kaniko, which only reads a root `.dockerignore`.

JVM flags baked into the brain image: `-XX:+UseSerialGC -XX:MaxRAMPercentage=50
-XX:InitialRAMPercentage=25 -XX:+ExitOnOutOfMemoryError` — against the chart's 768 Mi limit that is
a ~384 Mi heap (§7.2's 256–384 Mi). The JVM reads the cgroup CPU limit for its processor count
(2 with the chart's `limits.cpu: "2"`); set `-XX:ActiveProcessorCount` through the chart's
`bots.brainJavaOpts` only if the limit and the wanted rollout parallelism ever differ. No AppCDS
beyond the JDK's default archive: an application archive needs a training run at image-build time
and the brain starts in about a second without one.

### The pipeline — [`.github/workflows/images.yml`](../.github/workflows/images.yml)

Harbor is reachable only from the cluster's own Gitea Actions runner, so the workflow has three
jobs guarded on `github.server_url`, mirroring `server/.gitea/workflows/build-publish.yml`:

| Job | Runs on | When | Does |
|---|---|---|---|
| `build` | GitHub | every PR, push to `main`, tag | `docker buildx` both Dockerfiles, no push — proves the images build |
| `mirror` | GitHub | every push | pushes the ref to `gitea_admin/ai` on the self-hosted Gitea (`GITEA_HOST`, `GITEA_TOKEN`) |
| `publish` | Gitea runner | push to `main`, tag | kaniko → `sc-boardgame/ai-brain:<sha8>` (and `<tag>-<sha8>` + `<tag>` on a tag); `ai-strategist` once `strategist-app` is in `settings.gradle.kts` |

Secrets and variables are the server's set (`HARBOR_USERNAME`, `HARBOR_PASSWORD`, `HARBOR_CA`,
`SIBLING_REPO_TOKEN`, `RULES_ENGINE_REPO`/`RULES_ENGINE_REF`); every secret travels through `env:`,
never interpolated into a script. The engine revision is `.engine-ref`, as in `ci.yml`, and is
stamped on the image as `de.copjo.sc-boardgame.rules-engine-revision`.

## The chart — `server/charts/sc-game-server` ≥ 0.2.0, the `bots` block

The game server's chart renders the bots, so they exist exactly as long as the game's Argo CD
`Application` does. Values (the chart's `values.yaml` documents every key):

```yaml
bots:
  brainImage: registry.example.com/sc-boardgame/ai-brain:0.1.0            # required with seats
  strategistImage: registry.example.com/sc-boardgame/ai-strategist:0.1.0  # required for hard/commander
  seats:
    - { player: player2, tier: hard, profile: random }
    - { player: player3, tier: medium, profile: { doctrine: TURTLE, temperament: DEFENSIVE } }
  llm: { existingSecret: ai-player-llm, model: claude-opus-5, perGameTokenCap: 2000000 }
  # defaults: pacing brisk, healthPort 8080, strategistPort 8090, resources per §7.2,
  # readiness on /healthz, networkPolicy on (dnsNamespaceSelector openshift-dns)
```

Per seat: a `Deployment` `game-<shortId>-bot-<player>` (1 replica, `Recreate`) whose `brain`
container gets `SC_BASE=http://game-<shortId>-sc-game-server:7070` (the chart's own Service —
no Route, no CORS), `SC_SEAT`, `SC_TIER`, `SC_PROFILE` (`random` or `DOCTRINE:TEMPERAMENT`),
`SC_SEED` (the game's seed, so bot choices replay), `SCBG_SEAT_TOKENS` from the **same**
`tokens.existingSecret` key the server reads (the brain extracts its own entry), an `emptyDir`
journal at `/journal/decisions.jsonl`, readiness on `/healthz` and, for `hard`/`commander`,
`SC_STRATEGIST_URL=http://localhost:8090` plus the `strategist` container with `ANTHROPIC_API_KEY`
from `bots.llm.existingSecret`. Bot pods carry their own selector labels
(`app.kubernetes.io/name: sc-game-server-bot`), so the game Service never routes to one.

**NetworkPolicy is per pod.** `game-<id>-bots` allows every bot pod egress to the game pod on
7070 and to DNS (53 and 5353, OpenShift's CoreDNS pod port); `game-<id>-bots-llm` adds 443 to
everything outside the private ranges for pods labelled `sc-boardgame.io/strategist: "true"`.
Kubernetes cannot scope that to one container, so a hard seat's brain shares its pod's allowance —
it holds no credential to use it with — and an easy/medium pod has no route out at all. Ingress is
left open so `/metrics` can be scraped.

Deliberately no liveness probe on the brain: `/healthz` is 503 after 90 s without an event, which a
slow human turn also produces; readiness reflects it, a restart would only cost a re-bootstrap. A
brain started before its game server answers exits and is restarted with back-off — expected
during a game's first minute.

## The manager — seats with a controller

`POST /api/sessions` takes `seats: [{ controller: HUMAN|AI, tier?, profile? }]` (one per seat,
in order; absent = all human); the seat rows carry `controller`/`tier`/`profile` (migration V6,
append-only); `buildValues` emits the `bots` block above for the AI rows and nothing for a game
without them; claim, invite and reveal refuse a bot's seat; the browser labels it "AI · Hard" and
the owner alone sees a pinned doctrine. `PUT /api/sessions/:id/seats/:i/bot` `{ tier, profile? }`
and `DELETE` on the same path hand a free seat to a bot, or back, **on a running game**: the manager
merge-patches `spec` on the Argo CD `Application` and Argo adds or prunes one Deployment without
touching the game server (its Role already grants `patch` on `applications.argoproj.io`).

Manager configuration: `BOT_BRAIN_IMAGE`, `BOT_STRATEGIST_IMAGE` (the on/off switch — unset, a
game asking for an AI seat gets a 503 naming the variable), `BOT_LLM_SECRET` (`ai-player-llm`),
`BOT_LLM_MODEL` (`claude-opus-5`), `BOT_LLM_TOKEN_CAP` (2 000 000). Record: manager
`docs/implementation/phases/m9-ai-seats.md`.

## Cluster prerequisites

1. **The LLM Secret**, once, in the games namespace — never in a values file, never in Git:
   ```sh
   oc -n sc-games create secret generic ai-player-llm --from-literal=ANTHROPIC_API_KEY='<key>'
   ```
   Mounted only into strategist containers; a `hard`/`commander` pod without it sits in
   `CreateContainerConfigError`.
2. **The images in Harbor** (the pipeline above) and the manager configured with their references.
3. **Chart `sc-game-server` ≥ 0.2.0 published** (the server's tag pipeline).
4. **The quota** — below.

### The `sc-games` quota

`manager/deploy/platform/namespace.yaml` sizes `sc-games-quota` for 100 game servers at 20m/256Mi
each: requests 2500m CPU / 32Gi, limits 110 CPU / 110Gi, **115 pods**, 110 Deployments, 115
Services; the `LimitRange` caps a container at 2 CPU / 2Gi. (The architecture's "24 pods / 14 Gi"
figure was the earlier ten-game sizing; the fleet has since been resized, and the §7.2 advice
"~48 pods / 24 Gi for ten games with bots" is already exceeded.) Against that quota, each bot seat
costs:

| | requests | limits | pods |
|---|---|---|---|
| easy / medium seat (brain) | 250m / 384Mi | 2 / 768Mi | 1 |
| hard / commander seat (brain + strategist) | 300m / 512Mi | 2.5 / 1Gi | 1 |
| game server, for comparison | 20m / 256Mi | 1 / 1Gi | 1 |

So the ceiling that moves first is **requests.cpu**: one hard seat requests 15 game servers' worth
of CPU. At two bot seats per game, ten games with bots reserve ~5.5–6 CPU of requests, which the
2500m quota — sized just under the single node's ~2400m of free reservable CPU — cannot admit.
Three options, none of which this repository can take on its own:

- keep the quota and accept about **4 concurrent games with two bots each** (≈ 2.4 CPU requested);
- lower the brain's `requests.cpu` (values `bots.resources.brain.requests`) toward what a mostly
  idle seat measures — the tactician's bursts are what `limits` is for — and re-derive the quota;
- raise `requests.cpu`/`requests.memory` in `namespace.yaml` once the node has the headroom
  (it is deliberately set just under it today, so the quota fails before the scheduler does).

Pod count is not the first limit any more (115 covers 100 games; with bots, ~35 games of three
pods), nor is memory (32Gi of requests covers ~55 hard seats plus the servers). Recheck all three
after the first real games with bots, from the `/metrics` below.

## Operating a bot

- `oc -n sc-games get deploy -l sc-boardgame.io/component=ai-player` — every bot; add
  `,app.kubernetes.io/instance=game-<shortId>` for one game.
- `oc -n sc-games logs deploy/game-<shortId>-bot-player2 -c brain` — the seat client's log:
  `ai-brain: seat player2 on … tier=hard`, every `REJECTED …` (a bot bug), the final outcome
  (exit 0, or 2 if any command was rejected).
- `GET :8080/healthz` — `{"connected","lastEventAgeMs","rejections"}`, 200 while connected and fresh.
- `GET :8080/metrics` — Prometheus text: `bot_decisions_total{seat,cluster,provider}`,
  `bot_decision_seconds` (histogram), `bot_rejections_total` (must be 0), `bot_stream_connected`,
  `bot_last_event_age_seconds`, `bot_stalled` (1 after 5 min of silence on a connected stream — an
  engine stall looks like this from a seat, and so does a very slow human; alert, then look).
- The journal, one JSON object per decision, is at `/journal/decisions.jsonl` in the brain
  container (`oc cp`); it dies with the pod.
- A bot that keeps restarting in a game's first minute is waiting for the game server; one that
  restarts later is exiting on rejections (four in a row) or on OOM — the log says which.
