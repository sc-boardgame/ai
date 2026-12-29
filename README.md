# StarCraft: The Board Game AI

[![CI](https://github.com/sc-boardgame/ai/actions/workflows/ci.yml/badge.svg)](https://github.com/sc-boardgame/ai/actions/workflows/ci.yml)
[![CodeQL](https://github.com/sc-boardgame/ai/actions/workflows/codeql.yml/badge.svg)](https://github.com/sc-boardgame/ai/security/code-scanning)
[![OpenSSF Scorecard](https://api.scorecard.dev/projects/github.com/sc-boardgame/ai/badge)](https://scorecard.dev/viewer/?uri=github.com/sc-boardgame/ai)
[![Security Rating](https://sonarcloud.io/api/project_badges/measure?project=sc-boardgame_ai&metric=security_rating)](https://sonarcloud.io/summary/overall?id=sc-boardgame_ai)
[![License](https://img.shields.io/badge/license-AGPL--3.0-blue)](LICENSE)

Computer players for a digital version of *StarCraft: The Board Game* and its *Brood War*
expansion. An AI joins a game on the [`server`](https://github.com/sc-boardgame/server) like any
other player: it sees only what a human in its seat would see, and it picks from the same legal
moves.

The project is split into [`rulesEngine`](https://github.com/sc-boardgame/rulesEngine) (the
rules), [`server`](https://github.com/sc-boardgame/server) (runs one game),
[`ui-browser`](https://github.com/sc-boardgame/ui-browser) and
[`ui-console`](https://github.com/sc-boardgame/ui-console) (the clients) and
[`ai`](https://github.com/sc-boardgame/ai) (computer players).

## How it works

- **A language model plans.** With an API key for Anthropic, OpenAI or Google, the model plans each
  round, reconsiders before every order, and decides battles and other big choices.
- **The rules engine checks.** The AI plays each plan through in its own copy of the
  [`rulesEngine`](https://github.com/sc-boardgame/rulesEngine) and sends it back once if an order
  would not work.
- **Fast code does the rest.** Rules and simulations handle routine moves. Without an API key, or if
  the model doesn't answer in time, they play the whole game.

[`docs/system.md`](docs/system.md) describes all of this in detail.

## Getting started

You need a Java 25 JDK and checkouts of `rulesEngine` and `server` next to this one:

```sh
git clone https://github.com/sc-boardgame/rulesEngine
git clone https://github.com/sc-boardgame/server
git clone https://github.com/sc-boardgame/ai
cd ai
./gradlew build         # compile and run all tests
```

The versions this repository is tested with are in [`.engine-ref`](.engine-ref) and
[`.server-ref`](.server-ref). If Gradle doesn't find your JDK, add
`org.gradle.java.installations.paths=/path/to/jdk-25` to `~/.gradle/gradle.properties`.

### Watch AIs play each other

The arena plays whole games in one process, without a server or an API key:

```sh
./gradlew :sim:installDist
sim/build/install/sim/bin/sim 10 ai random --games      # 10 games, AI against random moves
```

### Play against the AI

Start a [`server`](https://github.com/sc-boardgame/server) and give the AI one of the player tokens
it prints:

```sh
./gradlew :brain-app:installDist
SC_BASE=http://localhost:7070 SC_SEAT=player2 SC_TOKEN=<token> \
  brain-app/build/install/brain-app/bin/brain-app
```

To let a language model plan, first start the strategist in a second terminal:

```sh
./gradlew :strategist-app:installDist
SC_STRATEGIST_MODE=anthropic ANTHROPIC_API_KEY=<key> \
  strategist-app/build/install/strategist-app/bin/strategist-app
```

Then start the AI with `SC_STRATEGIST_URL=http://localhost:8090` added. For the other providers use
`openai` with `OPENAI_API_KEY`, or `gemini` with `GEMINI_API_KEY`. Your provider bills you for the
model calls; `SC_TOKEN_CAP` limits the tokens per game (default 400,000).

## Layout

| Directory | Contents |
|---|---|
| `brain/` | Reads the game, routes decisions, plays the routine moves |
| `playbook/` | Named plays that span several orders |
| `tactician/` | Simulates possible moves with the rules engine |
| `strategist/` | Prompts, model providers and round plans |
| `api/` | The data exchanged between brain and strategist |
| `brain-app/`, `strategist-app/` | The two programs that run an AI player |
| `sim/` | The arena |
| `wire-contract/` | Tests against the real server |
| `charts/`, `deploy/` | Helm chart and deployment notes |
| `tools/` | Early experiments and benchmarks |

## Documentation

- [`docs/system.md`](docs/system.md): what is built and how it works. Start here to change the code.
- [`docs/architecture.md`](docs/architecture.md): the design and its reasons.
- [`docs/fixing-bot-behaviour.md`](docs/fixing-bot-behaviour.md): how to track down a move that makes
  no sense.
- [`docs/implementation-plan.md`](docs/implementation-plan.md): the roadmap.
- [`charts/sc-ai-bot`](charts/sc-ai-bot/README.md) and [`deploy/`](deploy/README.md): running AI
  players on Kubernetes.

## Contributing

Bug reports and pull requests are welcome; start with [CONTRIBUTING.md](CONTRIBUTING.md). Report
security problems privately, as described in [SECURITY.md](SECURITY.md).

## License

[AGPL-3.0-or-later](LICENSE). This is an unofficial fan project, not affiliated with Blizzard
Entertainment or Fantasy Flight Games. Game artwork, card text and rules belong to their owners
and are not covered by the license; see [NOTICE](NOTICE).
