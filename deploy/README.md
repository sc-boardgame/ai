# Deploying an AI player

How a bot reaches the cluster, what is in this repository for it, and what lives in the manager.
The design behind it is [`../docs/architecture.md`](../docs/architecture.md) §7.2; the system as
built is [`../docs/system.md`](../docs/system.md) §19; the chart's own contract is
[`../charts/sc-ai-bot/README.md`](../charts/sc-ai-bot/README.md).

```
 manager ──"fill player2 with a Hard bot, ai 1.2.0, my key"──┐
                                                             ▼
                     Secret game-9f3c1a2b-bot-player2-llm  (the owner's key, this seat only)
                     Application game-9f3c1a2b-bot-player2 (chart sc-ai-bot 1.2.0)
                                                             │
   sc-games namespace:  game-9f3c1a2b-sc-game-server         │  Deployment + Service :7070
                        game-9f3c1a2b-bot-player2-sc-ai-bot ◀┘  brain + strategist
                        game-9f3c1a2b-bot-player3-sc-ai-bot     brain
                        game-9f3c1a2b-tokens                    seat tokens, read by all three
```

**One release per seat, not per game.** Filling seat 3 creates one Argo CD `Application`; the game
server is neither re-rendered nor restarted, seat 2's pod is not touched, and the two seats may run
two different `ai` releases. Freeing the seat deletes that `Application` and its cascade finalizer
takes the Deployment with it. Deleting the game deletes all of them.

## The images

| Image | Built from | Main class | Port | Environment |
|---|---|---|---|---|
| `registry.example.com/sc-boardgame/ai-brain` | [`brain-app/Dockerfile`](../brain-app/Dockerfile) | `ai.app.Main` | 8080 (`/healthz`, `/metrics`) | `SC_BASE`, `SC_SEAT`, `SC_GAME_ID`, `SCBG_SEAT_TOKENS` (or `SC_TOKEN`), `SC_TIER`, `SC_PROFILE`, `SC_SEED`, `SC_PACING`, `SC_THINKING`, `SC_JOURNAL`, `SC_HEALTH_PORT`, `SC_WAIT_FOR_GAME`, `SC_STRATEGIST_URL`, `JAVA_OPTS` |
| `registry.example.com/sc-boardgame/ai-strategist` | [`strategist-app/Dockerfile`](../strategist-app/Dockerfile) | `ai.strategist.app.Main` | 8090 (`/v1/*`, `/healthz`, `/metrics`) | `SC_STRATEGIST_PORT`, `SC_STRATEGIST_MODE`, `SC_SEAT`, `SC_GAME_ID`, `SC_TOKEN_CAP`, `SC_MODEL_<KIND>`, `SC_EFFORT_<KIND>`, `ANTHROPIC_API_KEY` |

Both are multi-stage builds of the Gradle `installDist` output onto `eclipse-temurin:24-jre`,
running as UID 10001 with a root-owned, world-readable install tree (so OpenShift's arbitrary UID
works), exactly like `server/Dockerfile`. **The build context is the parent directory** holding
`ai/` and `rulesEngine/` side by side, because `settings.gradle.kts` finds the engine by walking up:

```sh
cd sc-boardgame/                      # the directory that contains ai/ and rulesEngine/
docker build -f ai/brain-app/Dockerfile      -t ai-brain:dev .
docker build -f ai/strategist-app/Dockerfile -t ai-strategist:dev .
```

`brain-app/Dockerfile.dockerignore` (BuildKit's per-Dockerfile ignore file) trims the context to
the two trees; CI copies it to the context root for kaniko, which only reads a root `.dockerignore`.

JVM flags baked into the brain image: `-XX:+UseSerialGC -XX:MaxRAMPercentage=50
-XX:InitialRAMPercentage=25 -XX:+ExitOnOutOfMemoryError` — against the chart's 768 Mi limit that is
a ~384 Mi heap (§7.2's 256–384 Mi). The JVM reads the cgroup CPU limit for its processor count
(2 with the chart's `limits.cpu: "2"`); set `-XX:ActiveProcessorCount` through the chart's
`brain.javaOpts` only if the limit and the wanted rollout parallelism ever differ.

## Releasing

GitHub is the source of truth and verifies; the cluster's own Gitea runner is the only machine
that can reach Harbor, so it is the only one that publishes.

| Workflow | Runs on | When | Does |
|---|---|---|---|
| [`.github/workflows/ci.yml`](../.github/workflows/ci.yml) | GitHub | PRs, pushes to `main` | wire-manifest gate, then compile and the whole suite against the `.engine-ref` / `.server-ref` checkouts |
| [`.github/workflows/push-to-gitea.yml`](../.github/workflows/push-to-gitea.yml) | GitHub | every push | mirrors the branch or tag to `gitea_admin/ai` |
| [`.gitea/workflows/build-publish.yml`](../.gitea/workflows/build-publish.yml) | Gitea | every push | `verify`, `chart-lint`, and `build-images` → both images at `:<sha8>` |
| ” | Gitea | **tags only** | `publish-chart` → both images at `:<tag>` and `:<tag>-<sha8>`, and `sc-ai-bot` at the tag's semver |

**A tag is an AI release.** `helm package --version <tag without v> --app-version <tag>-<sha8>`
means the published chart already names the images it was built beside, so the manager selects a
*chart version* and never an image tag, and the two cannot disagree. A non-semver tag publishes the
images and skips the chart, loudly: the manager only lists `x.y.z` versions, because "latest" has
to mean something.

```sh
git tag v1.2.0 && git push origin v1.2.0     # → ai-brain:v1.2.0, ai-strategist:v1.2.0, sc-ai-bot 1.2.0
```

Secrets and variables are the server's set — `HARBOR_USERNAME`, `HARBOR_PASSWORD`, `HARBOR_CA`,
`SIBLING_REPO_TOKEN`, `GITEA_TOKEN`, and the `RULES_ENGINE_REPO`/`RULES_ENGINE_REF`,
`SERVER_REPO`/`SERVER_REF` variables. Every secret travels through `env:`, never interpolated into
a script body. The engine revision comes from `.engine-ref` and is stamped on both images as
`de.copjo.sc-boardgame.rules-engine-revision`.

## The chart

[`charts/sc-ai-bot`](../charts/sc-ai-bot) — read its README for the values and the reasoning. The
manager builds them inline as `valuesObject` on the `Application`; the only ones with no default
are `seat.gameId`, `seat.player`, `game.url` and `tokens.existingSecret`.

Two things are worth repeating here because they decide what an operator has to provide:

* **Only the `hard` tier runs the strategist**, so only a `hard` seat needs a provider key.
  `commander` is a deeper search at the same cost as `medium`.
* **The key is never a chart value, and never yours.** The chart names a Secret; the manager mints
  `game-<shortId>-bot-<player>-llm` from the key the seat's owner typed into the web UI. There is
  no shared, operator-provided credential — deliberately, so that one key never ends up behind
  every bot in the fleet.

## From the web UI

Nothing at game creation asks who will play which seat — that is not knowable then. Later, on the
game page, the owner hands a still-free seat to a bot and chooses the **difficulty** and the **AI
version** (an `ai` release tag; the newest published by default). A `hard` seat opens a planner submenu:
their **own API key** — required, there is no other — plus the **model** and the **effort** for the
round plan, and a **token budget** for the whole game. Everything else is a chart default.

Model and effort reach the container as `SC_MODEL_DEEP` and `SC_EFFORT_DEEP`, and touch the round
plan alone; the draft, the battle stance and the reflection memo stay on the cheaper models the
ladder puts them on. Left alone, neither is sent at all, so the seat follows the ladder as it moves.
The budget is `SC_TOKEN_CAP`: spending it out drops the seat back to its tactical layers for the
rest of the game rather than stopping it.

The manager writes the seat row, then creates the seat's Secret and its `Application`. It refuses
before writing anything if the registry publishes no `sc-ai-bot` chart (503) or if the request
describes a bot that cannot exist — a `hard` seat with no key, or planner settings on a tier with
no planner (422). If the platform call fails afterwards the row goes back to `HUMAN` and the
failure is audited, because a seat the database calls AI while nothing plays it is a game that
waits forever.

## Cluster prerequisites

1. **The images and the chart in Harbor** — a tag, per *Releasing* above.
2. **No LLM Secret for you to create** — but there is still one per seat, and it is load-bearing.
   The manager mints `game-<shortId>-bot-<player>-llm` from the key its owner typed in, before the
   seat's `Application`, and deletes it after. Nothing to provision, nothing to rotate.

   It stays a `Secret` rather than becoming a plain chart value because chart values travel *into*
   the Argo CD `Application`'s `spec`: an ordinary namespaced object that `kubectl get application
   -o yaml`, the Argo CD UI and `helm get values` all print in full, with none of a `Secret`'s RBAC
   separation. Removing the Secret would not remove the key from the cluster — it would move it
   somewhere more people can read.
3. **The manager's RBAC**: it already creates and deletes `Application`s and Secrets in these two
   namespaces, which is exactly what a bot needs. Nothing new.
4. **The quota** — below.

### The `sc-games` quota

`manager/deploy/platform/namespace.yaml` sizes `sc-games-quota` for 100 game servers at 20m/256Mi
each: requests 2500m CPU / 32Gi, limits 110 CPU / 110Gi, **115 pods**, 110 Deployments, 115
Services; the `LimitRange` caps a container at 2 CPU / 2Gi. Against that, each bot seat costs:

| | requests | limits | pods |
|---|---|---|---|
| easy / medium / commander seat (brain) | 100m / 384Mi | 2 / 768Mi | 1 |
| hard seat (brain + strategist) | 150m / 576Mi | 3 / 1.25Gi | 1 |
| game server, for comparison | 20m / 256Mi | 1 / 1Gi | 1 |

**`requests.cpu` is the ceiling that moves first**: one hard seat reserves as much as seven game
servers. At two bot seats per game, ten such games reserve ~2–3 CPU of requests against a 2500m
quota sized just under the single node's free reservable CPU. Three options, none of which this
repository can take on its own:

- keep the quota and accept roughly **8–10 concurrent games with two bots each**;
- lower `brain.resources.requests.cpu` toward what a mostly idle seat measures — the tactician's
  bursts are what `limits` is for — and re-derive the quota;
- raise the quota in `namespace.yaml` once the node has the headroom.

Pod count is not the first limit (115 covers 100 games; with bots, ~35 games of three pods), nor is
memory. Recheck all three after the first real games with bots, from the metrics below.

## Operating a bot

- `oc -n sc-games get deploy -l sc-boardgame.io/component=ai-player` — every bot; add
  `,sc-boardgame.io/game-id=<uuid>` for one game's, or `,sc-boardgame.io/tier=hard` for the
  expensive ones.
- `oc -n openshift-gitops get applications -l sc-boardgame.io/component=ai-player` — the releases
  behind them, with the AI version each is pinned to in `spec.sources[0].targetRevision`.
- `oc -n sc-games logs deploy/game-<shortId>-bot-<player>-sc-ai-bot -c brain` — the seat client's
  log: `ai-brain: seat player2 on … tier=hard`, every `REJECTED …` (a bot bug), and the final
  outcome (exit 0, or 2 if any command was rejected).
- `GET :8080/healthz` — `{"connected","lastEventAgeMs","rejections"}`, 200 while connected and fresh.
- `GET :8080/metrics` — `bot_decisions_total{seat,cluster,provider}`, `bot_decision_seconds`
  (histogram), `bot_rejections_total` (must be 0), `bot_stream_connected`,
  `bot_last_event_age_seconds`, `bot_stalled` (1 after 5 min of silence on a connected stream — an
  engine stall looks like this from a seat, and so does a very slow human; alert, then look).
- The journal, one JSON object per decision, is at `/journal/decisions.jsonl` in the brain
  container (`oc cp`); it dies with the pod.
- A bot that keeps restarting in a game's first minute is waiting for the game server; one that
  restarts later is exiting on rejections (four in a row) or on OOM — the log says which.
- A `hard` pod stuck in `CreateContainerConfigError` is a missing LLM Secret. The chart refuses to
  render without one named, so it means the Secret was deleted after the fact — re-fill the seat,
  and its owner will have to supply the key again, because nothing kept a copy.
