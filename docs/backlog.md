# Module 1 sprint: December 2–6, 2026

Targets, not guarantees. A = engine; B = platform; release is joint. Confirm assignments and exact defense/submission date. Estimates exclude integration surprises. Prioritize 30 core and 20 harness points, then one-point integrations.

| Target | Key | Deliverable | Owner | Depends on |
|---|---|---|---|---|
| Dec 2 | SET-01 | Agree interfaces and bootstrap | A | — |
| Dec 2 | ENG-01 | Native agent loop and LiteLLM HTTP client | A | SET-01 |
| Dec 2 | PLAT-01 | LiteLLM gateway and isolated shell executor | B | SET-01 |
| Dec 3 | ENG-02 | Filesystem, AGENTS.md and SKILL.md | A | ENG-01 |
| Dec 3 | PLAT-02 | Shared service, session store, CLI and Telegram | B | SET-01, ENG-01 |
| Dec 4 | ENG-03 | Context accounting and compaction | A | ENG-01 |
| Dec 4 | ENG-04 | Persistent memory and vector retrieval | A | ENG-01, PLAT-02 |
| Dec 4 | PLAT-03 | Persistent queue, reminders and observability | B | PLAT-02, PLAT-01 |
| Dec 5 | ENG-05 | MCP client and GitHub integration | A | ENG-01 |
| Dec 5 | PLAT-04 | Personal and external calendars | B | PLAT-02 |
| Dec 5 | ENG-06 | Web search tool | A | ENG-01 |
| Dec 6 | REL-01 | Release, end-to-end testing and defense | A | ENG-02, PLAT-01, PLAT-02, ENG-03, ENG-04, PLAT-03, ENG-05, PLAT-04, ENG-06 |

## SET-01 — Agree interfaces and bootstrap
- [ ] Agree message, tool, executor, session and channel contracts
- [ ] Merge initial build; confirm helper library rules

## ENG-01 — Native agent loop and LiteLLM HTTP client
- [ ] Native tools and tool_calls with matched result IDs
- [ ] Fake-model tests, limits and failure handling

## PLAT-01 — LiteLLM gateway and isolated shell executor
- [x] Compose gateway, budget and model aliases (20 USD/month; main/fast verified)
- [x] Docker sandbox default, no host fallback, limits and Bash/PowerShell 7 support
- [x] Prove isolation and shell behavior with tests

## ENG-02 — Filesystem, AGENTS.md and SKILL.md
- [ ] Bounded read/edit/tree with path jail and symlink tests
- [ ] Scoped instructions and lazy skill loading

## PLAT-02 — Shared service, session store, CLI and Telegram
- [ ] One service and durable sessions, owner-only bot, CLI resumes same conversation (implemented; live Telegram/CLI demo pending local bot setup)
- [x] Both interfaces visibly named бурмалда (CLI banner and Telegram replies; set the bot display name in BotFather too)

## ENG-03 — Context accounting and compaction
- [ ] Estimate context before call, reserve output budget, summarize old turns through gateway
- [ ] Preserve tool-call pairs and full history; test long session

## ENG-04 — Persistent memory and vector retrieval
- [ ] Postgres/pgvector with embeddings through gateway
- [ ] Remember, recall, forget; retrieve facts across sessions

## PLAT-03 — Persistent queue, reminders and observability
- [x] Persist conversation tasks, preserve order, recover pending work and commit history/result atomically
- [x] Deduplicate Telegram updates and resume saved reply delivery, including confirmed long-message parts
- [x] Shared durable task queue and reminder delivery after restart (once/daily/weekly; list and cancellation; offline model/API and PostgreSQL checks)
- [x] Structured JSONL logs, OpenTelemetry/Jaeger traces and the LiteLLM spend dashboard (local export/storage and failure/privacy checks verified)

## ENG-05 — MCP client and GitHub integration
- [ ] Initialize, list and call tools over stdio with timeouts
- [ ] Demonstrate real GitHub MCP read with controlled credentials

## PLAT-04 — Personal and external calendars
- [x] Google Calendar read/create with persisted owner approval across CLI and Telegram; fake OAuth/API and PostgreSQL checks (live owner authorization/demo pending)
- [x] Read-only external ICS schedule, bounded recurrence expansion and timezone handling; fake-HTTP checks, configurable public F1 feed

## ENG-06 — Web search tool
- [ ] Search results with titles, URLs and snippets; bounded untrusted output

## REL-01 — Release, end-to-end testing and defense
- [ ] Both developers rehearse rubric demo and verify evidence
- [ ] Each registers for defense and submits own artifact
- [ ] Tag tested release; document remaining gaps
