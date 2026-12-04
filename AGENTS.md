# Agent guide

This repository is a Telegram bot that monitors Zara product pages for size availability (Spring Boot, Java 21, Maven).

- Read [CLAUDE.md](CLAUDE.md) first. Despite its name it is the project guide for every agent: architecture, commands, conventions, caveats.
- Then read [project-map/README.md](project-map/README.md), starting with `project-map/generated/status.md`. The map gives the structure, Spring beans, endpoints, dependencies, test coverage, git history and diagrams, regenerated on every commit.
- Build and test with a **JDK 21**. On JDK 23+ Lombok silently stops working and the build fails with misleading errors.
- Hermetic tests (no Docker, no network): `./mvnw test '-Dtest=!ZaraBotApplicationTests,!ZaraApiClientTest'`.
- Work test-first for behaviour changes. Use only `/** */` block comments above methods and types, no inline `//`.
- Commit messages: a short English report of the work done, with no AI attribution or `Co-Authored-By` lines.
- Never commit secrets (`.env` is gitignored), and do not push: the maintainer pushes.
