# бурмалда

Personal AI assistant — Module 1. The Docker executor and LiteLLM infrastructure are implemented. Main still prints the project banner; the agent loop is not connected yet.

## Local development

Use JDK 21, the included Gradle wrapper and Docker with Linux containers. On Windows use `gradlew.bat`.

Start Ollama separately and install `qwen2.5:7b`. Copy `infra/gateway.env.example` to `infra/gateway.env` and fill `LITELLM_MASTER_KEY`, `LITELLM_SALT_KEY` and `POSTGRES_PASSWORD` with your own random values. Use an `sk-` prefix for the master key and URL-safe characters for the database password. Keep the salt key stable. Cloud provider keys can remain empty.

If Docker is not on PATH, set `BURMALDA_DOCKER_EXECUTABLE` to its full path. The `run` task builds the sandbox image and starts PostgreSQL/LiteLLM using `infra/compose.yml` before Java. The gateway is available at http://127.0.0.1:4000; Admin UI is at `/ui` (user `admin`, password: master key). Containers remain running after Java exits.

```sh
./gradlew clean build
./gradlew --console=plain run
```

SET-01 contracts live in `dev.burmalda.contract`. The offline tool-call example runs as part of the test suite. See `docs/decisions.md` for ownership and integration behavior.

`test` runs offline checks by default. To include Docker tests with a running engine and prebuilt sandbox image, set `$env:BURMALDA_DOCKER_TESTS = "true"` in PowerShell, then run `./gradlew.bat test`. Remove the variable afterwards with `Remove-Item Env:BURMALDA_DOCKER_TESTS`.

## Configuration

`.env.example` contains sandbox and planned application settings. `infra/gateway.env` belongs to Compose and LiteLLM only. Java does not automatically load `.env` files. Never commit secrets or pass provider/admin keys to the Java agent or sandbox; the application needs a separate virtual gateway key.

Models are configured in `infra/litellm.yml`: `main` and `fast` currently share `qwen2.5:7b`. `OLLAMA_API_BASE` in the gateway environment points to the external Ollama; `host.docker.internal` refers to the host from inside Docker. Ollama must listen on an address reachable from the containers. Sandbox limits are listed in `.env.example`; only the session folder is mounted at `/workspace`.

The gateway budget is 20 USD per calendar month (`max_budget: 20`, `budget_duration: 1mo`). Zero-priced local Ollama calls do not consume this monetary allowance.

## Status

PLAT-01: isolated Bash/PowerShell execution, shared infrastructure startup, gateway authentication, native tool calling and persisted token usage are verified. All 79 enabled tests passed on Windows with Docker Desktop; two POSIX-only tests were skipped. The monthly budget was applied and confirmed through the gateway API. The `embed` route belongs to the memory integration. The Java gateway client, agent loop and other project stages remain separate work. See `docs/backlog.md` and `docs/rubric-evidence.md`.
