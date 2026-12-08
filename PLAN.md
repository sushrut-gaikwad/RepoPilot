# RepoPilot build plan

Budget: 5 hours. Items marked (stretch) get cut first; the core flow never does.

## Phase 0 — Setup
- [x] Maven skeleton (Spring Boot 3.5, Java 21) + wrapper
- [x] docker-compose with `pgvector/pgvector:pg16`
- [x] Flyway `V1__init.sql` (app_user, repository, code_chunk with HNSW + GIN, chat_message)
- [x] `.env.example`, `.gitignore`, `PLAN.md`
- [x] `@Disabled` NVIDIA smoke test (chat + embeddings)
- [x] Run smoke test with real key — spec models are EOL (410); switched to Nemotron 3.5 chat + embed (see README Decisions)

## Phase 1 — Auth + GitHub
- [x] Security config: GitHub OAuth2 login, cookie CSRF, `/api/**` returns 401 JSON
- [x] User upsert on login, `GET /api/me`
- [x] `GitHubClient`: list repos, repo info, head SHA, tarball download + extract
- [x] `GET /api/github/repos` with index status
- [x] WireMock tests for GitHub client + tarball extraction (incl. zip-slip, symlinks, size caps)
- [x] Testcontainers tests: 401 for anonymous API, CSRF cookie flow, user upsert, repos + index status

## Phase 2 — Indexing
- [x] `FileFilter` (binaries, size, dirs, lock/minified/generated, images, file cap)
- [x] `LineWindowChunker`, `JavaAstChunker`, `MarkdownChunker` + exact line-number tests
- [x] `NvidiaEmbeddingClient` (batching, retry/backoff, rate limit, `passage`/`query`)
- [x] Async `IndexingService` with status/progress, SHA idempotency
- [x] Repo endpoints: `POST/GET /api/repos`, `GET/DELETE /api/repos/{id}`
- [x] Testcontainers integration test over `fixture-repo` with stubbed embeddings
- [x] V2 migration: `chunks_embedded` for a real embedding progress bar

## Phase 3 — Retrieval + answers
- [x] `HybridRetriever` (vector top-20 + FTS top-20) + `ReciprocalRankFusion` (k=60) + range merge
- [x] `PromptBuilder` + `prompts/answer.txt`
- [x] `NvidiaChatClient` streaming
- [x] `POST /api/repos/{id}/ask` SSE (token / citations / done)
- [x] `CitationParser` + `CitationValidator` → GitHub links
- [x] Chat history + `GET /api/repos/{id}/messages`
- [x] Tests: RRF, prompt formatting, citations, ownership (user A ≠ user B)
- [x] (stretch) follow-up question rewriting
- [x] (stretch) per-user rate limit on `/ask`

## Phase 4 — Frontend
- [x] Vite + React + TS app: Landing, Repos, Chat (hash routes, 2 s progress polling, search)
- [x] Streamed Markdown with syntax highlighting, citation chips (pending → verified/unverified), Sources list
- [x] `frontend-maven-plugin` → single runnable jar (`-Dskip.frontend=true` skips it)
- [ ] (stretch, cut) snippet side panel — citations don't carry code yet; chips open GitHub instead

## Phase 5 — Polish
- [x] Dockerfile (multi-stage, non-root) + full `docker compose up --build` (verified: app healthy, serves UI, OAuth redirect)
- [x] GitHub Actions CI (`./mvnw verify` + Docker image build) — not run yet: repo has no GitHub remote
- [x] Actuator health (`/actuator/health`, liveness/readiness, DB)
- [x] Evaluation: 2 × 10 labelled questions, real NVIDIA models; hit@8, MRR, citation validity, grounded answers (`eval/results.md`)
- [x] Prompt v2 after eval showed the model rarely used the citation format (grounded answers 10% → 70% on repopilot-self)
- [x] Embedding batches rejected by NVIDIA content screening (422) are bisected; only flagged chunks skipped
- [x] README: pitch, Mermaid diagrams, design decisions, setup, API, evaluation, limitations, future work
- [ ] Screenshots/GIF in `docs/screenshots/` (placeholders in README)
- [ ] Real end-to-end run with GitHub sign-in on :8080 (blocked while another app holds the port)
