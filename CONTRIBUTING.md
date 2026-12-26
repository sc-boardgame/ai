# Contributing

Read [`README.md`](README.md) and [`docs/`](docs). The build needs checkouts of [rulesEngine](https://github.com/sc-boardgame/rulesEngine) and [server](https://github.com/sc-boardgame/server) next to it, at the revisions pinned in [`.engine-ref`](.engine-ref) and [`.server-ref`](.server-ref).

A Java 24 JDK.

```sh
./gradlew build         # compile + tests
./gradlew :sim:test     # in-process arena games
```

- Open an issue first for larger changes.
- PR titles follow [Conventional Commits](https://www.conventionalcommits.org/) (`fix:`, `feat:`, ...); PRs are squash-merged.
- Logic changes need tests.
- No artwork, card scans or rulebook pages from the published game.

Contributions are licensed under the [AGPL-3.0-or-later](LICENSE).
