# бурмалда
Personal AI assistant — Module 1. This is a runnable Java banner and repository scaffold, not yet an implemented assistant.

## Local development
Use JDK 21 and the included Gradle wrapper. On Windows use `gradlew.bat`.

```sh
./gradlew clean build
./gradlew --console=plain run
```

SET-01 contracts live in `dev.burmalda.contract`. The offline tool-call example runs as part of the test suite. See `docs/decisions.md` for ownership and integration behavior.

## Configuration
`.env.example` and `infra/gateway.env.example` describe planned configuration only. No provider credentials go into the Java app or agent sandbox. Never commit actual secrets. See AGENTS.md and docs/decisions.md.

## Status
CI runs the Gradle Wrapper build on Linux, Windows and macOS. Docker Compose validation activates when infra/compose.yml exists. No actual agent, Compose services, deployment or provider integrations are included yet.
