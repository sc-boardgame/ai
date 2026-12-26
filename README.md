# ai

[![CI](https://github.com/sc-boardgame/ai/actions/workflows/ci.yml/badge.svg)](https://github.com/sc-boardgame/ai/actions/workflows/ci.yml)
[![CodeQL](https://github.com/sc-boardgame/ai/actions/workflows/codeql.yml/badge.svg)](https://github.com/sc-boardgame/ai/security/code-scanning)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/sc-boardgame/ai/badge)](https://scorecard.dev/viewer/?uri=github.com/sc-boardgame/ai)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=sc-boardgame_ai&metric=security_rating)](https://sonarcloud.io/summary/overall?id=sc-boardgame_ai)
[![License](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)

AI players for the digital *StarCraft: The Board Game* — the seat-side counterpart to
[`rulesEngine`](https://github.com/sc-boardgame/rulesEngine) (the rules), [`server`](https://github.com/sc-boardgame/server) (one game over HTTP/SSE),
[`ui-console`](https://github.com/sc-boardgame/ui-console)/[`ui-browser`](https://github.com/sc-boardgame/ui-browser) (human clients) and
[`manager`](https://github.com/sc-boardgame/manager) (lobby and provisioning).

**Status: milestone A1 (the reflex bot) is built, with the first pieces of A2 and A3.** What exists:

- [`docs/architecture.md`](docs/architecture.md) — the design: what kind of decision problem the
  game is, how board-game AIs are normally built, why a layered hybrid (rule-based reflex →
  simulation search on the embedded engine → optional LLM strategist) is the right shape here, and
  how to build and deploy it on the existing Kubernetes setup.
- [`docs/system.md`](docs/system.md) — **what is built and how it works**: the seat model, the
  router and reflex policies, profiles, the playbook, the evaluator, the arena, the wire codec and
  the HTTP/SSE seat client. Read this to work on the code.
- [`docs/implementation-plan.md`](docs/implementation-plan.md) — the roadmap (A1–A7) with the
  status of every work package.
- [`docs/fixing-bot-behaviour.md`](docs/fixing-bot-behaviour.md) — **how to work a behaviour bug
  report** ("the Medium bot did X, which makes no sense"): symptom → decision cluster → code, how
  to reproduce a decision from a journal or a bug-report issue, what a fix may touch, and what has
  to be proven before it ships.
- `brain/`, `playbook/`, `tactician/`, `strategist/`, `sim/`, `brain-app/`, `strategist-app/`,
  `wire-contract/` — the Gradle modules (below).
- [`charts/sc-ai-bot`](charts/sc-ai-bot) and [`deploy/README.md`](deploy/README.md) — how a seat
  becomes a running bot.
- [`tools/autoplay`](tools/autoplay), [`tools/bench`](tools/bench) — the A0 spikes that produced
  the measurements in the architecture's Appendix A.

## The design in one paragraph

A bot is an ordinary seat: it reads the redacted `PlayerView`, asks the server what is legal, and
submits one of the offered commands. Inside, decisions are routed by class. Mechanical decisions
(~45 % of a round) go to rule-based *reflex* policies. Tactical clusters — moving units, arranging
skirmishes, playing Combat cards, buying things — go to a *tactician* that samples the hidden
information (hands, decks, face-down orders) and evaluates candidate macro-actions by running the
real `rulesEngine` in-process. Strategic decisions — the four orders of a Planning phase, which
Event card to play, what to research — take a plan from an optional LLM *strategist* that thinks
asynchronously on the opponents' time, publishes plans with precomputed contingencies, and never
emits commands directly; the fast layers wait for it only when a surprise score says the board
changed enough to be worth it, within a per-round thinking clock. Plans are expressed in named *plays* from a
playbook — multi-order procedures such as "Build below Mobilize to found a base" with their
preconditions, stack constraints and execution scripts — which the reflex planner, the tactician and
the strategist all share. A per-seat *policy profile*
(doctrine such as Special-Victory rush or turtle, temperament, evaluator weights, decision
temperature, persona) is chosen or randomized per game and shapes every layer. Every layer is a
complete player without the layers above it, which is also the difficulty ladder. Deployment is
one pod per AI seat with two containers — a JVM `brain` and, on the Hard tier, a `strategist` —
rendered by **this repository's own `sc-ai-bot` Helm chart**, one release per seat, created by the
manager when an owner fills a seat and deleted when they free it or the game ends.

## Layout

```
api/            the brain <-> strategist contract: SituationReport, Plan, the plan JSON schema, validation
brain/          seat model, router, reflex policies, profiles, threat map, evaluator, journal, wire codec
playbook/       named plays as data, play grounding, the play-driven and the plan-aware order planners
tactician/      the determinizer, rollouts on the embedded engine, the tactical (Medium) bot
strategist/     the Strategist port and adapters (Claude, recorded, null), context builder, knowledge base,
                plan cache, scheduler, contingencies, surprise score, the Hard seat
strategist-app/ the strategist container: the brain <-> strategist HTTP API, metrics, main, Dockerfile
sim/            the arena: bot vs bot in process, random baseline, ladder, CLI, the Hard factory
brain-app/      the brain container: HTTP/SSE seat client, env config, /healthz, /metrics, main, the Hard tier, Dockerfile
wire-contract/  tests only: codec agreement with the server, end-to-end game against the real server
charts/         sc-ai-bot: one Helm release per AI seat, published to the registry on every tag
deploy/         how a bot reaches the cluster: images, releases, prerequisites, quota, operations
tools/          the A0 spikes
docs/           architecture, system description, implementation plan, milestone records
```

A **tag of this repository is an AI release**: the two images and the `sc-ai-bot` chart are
published together, and the chart version is what the manager's AI-version selector offers. See
[`deploy/README.md`](deploy/README.md).

Not yet done (see the plan): the strategist's battle-stance call, journals that survive a bot's
pod (the post-mortem in `sim` rates a real game from the server's journal and the bot's, which are
still collected by hand), and running any of the deployment on the cluster — the images, the chart, the manager's AI seats, `/metrics`
and the wire-manifest gate are built and tested but unproven against a real cluster.

## Build and run

Requires a **Java 24 JDK** and the `rulesEngine` sibling checkout (and, for the `wire-contract`
tests, the `server` sibling checkout), exactly like `server`:

```sh
./gradlew build                      # compile + every module's tests
./gradlew :sim:installDist && sim/build/install/sim/bin/sim 50 reflex random --games
./gradlew :brain-app:installDist
SC_BASE=http://localhost:7070 SC_SEAT=player2 SC_TOKEN=<seat token> brain-app/build/install/brain-app/bin/brain-app
```

`gradle.properties` forbids Gradle from downloading a JDK; point it at one with
`org.gradle.java.installations.paths=/path/to/jdk-24` in `~/.gradle/gradle.properties` if the JDK
is not on the default search path.

## Releasing

Merging release-please's release PR tags the release, and Gitea publishes it. Renovate keeps
`.engine-ref` and `.server-ref` current through `fix(deps)` PRs. Use conventional commit subjects
(`feat:`, `fix:`, …), or a change never triggers a release. Which release PRs to merge across the
repos, and in which order, is in [the cross-repo release
guide](https://github.com/sc-boardgame/manager/blob/master/docs/releasing.md).

## License

[AGPL-3.0-or-later](LICENSE). Unofficial fan project, not affiliated with Blizzard
Entertainment or Fantasy Flight Games; see [NOTICE](NOTICE).
