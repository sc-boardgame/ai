# ai

AI players for the digital *StarCraft: The Board Game* — the seat-side counterpart to
[`rulesEngine`](../rulesEngine) (the rules), [`server`](../server) (one game over HTTP/SSE),
[`ui-console`](../ui-console)/[`ui-browser`](../ui-browser) (human clients) and
[`manager`](../manager) (lobby and provisioning).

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
- `brain/`, `playbook/`, `sim/`, `brain-app/`, `wire-contract/` — the Gradle modules (below).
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
complete player without the layers above it, which is also the difficulty ladder. Deployment v1 is
one pod per AI seat with two containers — a JVM `brain` and, for LLM tiers, a `strategist` —
rendered by the game server's Helm chart from the game's values and torn down with the game.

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
deploy/         how the bots reach the cluster: images, chart values, manager fields, quota, operations
tools/          the A0 spikes
docs/           architecture, system description, implementation plan, milestone records
```

Not yet done (see the plan): the strategist's reflection memo and battle-stance calls, and running any
of the deployment on the cluster — images, the chart's `bots` block, the manager's AI seats, `/metrics` and
the wire-manifest gate are built but unproven there; see
[`docs/plans/track-d-deployment.md`](docs/plans/track-d-deployment.md).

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
