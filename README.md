# бурмалда
Personal AI assistant — Module 1. This is a runnable Java banner and repository scaffold, not yet an implemented assistant.

## Local development
Use JDK 21 or newer (JDK 25 supported), Git and GitHub CLI. The build targets Java 21. The initial maintainer must generate the Gradle Wrapper using an installed Gradle 9.x (9.1+ on JDK 25): Python 3 is only needed for importing issues. Docker will be needed for infrastructure.

```sh
gradle wrapper --gradle-version 9.1.0 --distribution-type bin
./gradlew --version
./gradlew clean build
./gradlew --console=plain run
```

Commit `gradlew`, `gradlew.bat` and `gradle/wrapper/` before pushing. Once committed, teammates use `./gradlew` (Windows: `gradlew.bat`) without installing Gradle.

## Configuration
`.env.example` and `infra/gateway.env.example` describe planned configuration only. No provider credentials go into the Java app or agent sandbox. Never commit actual secrets. See AGENTS.md and docs/decisions.md.

## Status
CI runs the Gradle Wrapper build on Linux, Windows and macOS. Docker Compose validation activates when infra/compose.yml exists. No actual agent, Compose services, deployment or provider integrations are included yet. The Wrapper must be generated locally before the first push; it is not included in this archive.
