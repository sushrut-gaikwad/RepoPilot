# CLAUDE.md — RepoPilot

## What this project is
RepoPilot is a Java RAG app for asking questions about GitHub repositories. A user signs in with GitHub, picks a repo, the backend indexes it, and the user asks questions in plain English. Every answer cites the exact file and line range it relies on, e.g. `src/main/java/com/acme/auth/JwtFilter.java:42-67`, linked to GitHub at the indexed commit.

This is a resume/portfolio project built under a 5-hour budget: prefer a small, working, tested, well-documented system over a large unfinished one.

## Tech stack (do not swap without a reason noted in README "Decisions")
- Java 21, Spring Boot 3.x (latest stable), Maven with wrapper (`./mvnw`)
- Spring Security OAuth2 Login with GitHub (scopes `read:user repo`)
- PostgreSQL 16 + pgvector (`pgvector/pgvector:pg16`), Flyway migrations
- Spring JDBC `JdbcClient` for vector/keyword queries; JPA allowed for plain tables
- NVIDIA API (OpenAI-compatible) via a hand-written `RestClient` wrapper — **no Spring AI, no LangChain4j**
- JavaParser for AST-aware Java chunking; Apache Commons Compress for tarballs
- SSE (`SseEmitter`) for streaming answers
- Frontend: React + TypeScript + Vite in `/frontend`, built into Spring `static/` via `frontend-maven-plugin`
- Tests: JUnit 5, AssertJ, Mockito, Testcontainers (pgvector), WireMock
- Docker multi-stage `Dockerfile`, `docker-compose.yml`, GitHub Actions CI

## NVIDIA API — facts that matter
- Base URL `https://integrate.api.nvidia.com/v1`, header `Authorization: Bearer ${NVIDIA_API_KEY}`
- Chat: `POST /chat/completions`, default model `nvidia/nemotron-3.5-lightning-30b-a3b` (send `chat_template_kwargs: {enable_thinking: false}`), temperature ~0.1, supports `stream: true` (SSE `data:` lines, ends with `data: [DONE]`)
- Embeddings: `POST /embeddings`, default model `nvidia/nemotron-3.5-embed-1b` (send `dimensions: 1024`). Body includes `input_type`, `encoding_format: "float"`, `truncate: "END"`
- **`input_type: "passage"` when indexing chunks, `input_type: "query"` for user questions.** Never mix these up.
- Batch embeddings (32–64 inputs), retry with exponential backoff on 429/5xx, rate-limit calls (free tier)
- Models are configurable via env (`NVIDIA_CHAT_MODEL`, `NVIDIA_EMBEDDING_MODEL`, `NVIDIA_EMBEDDING_DIMENSIONS`). Keep dimensions ≤ 2000 (pgvector HNSW limit) and in sync with the Flyway migration
- If a model returns 404/unavailable, check `GET /v1/models` and tell the user; don't guess

## Architecture in one paragraph
**Indexing:** download repo tarball at head commit SHA → filter files → chunk (each chunk keeps `path`, `startLine`, `endLine`, 1-based inclusive) → embed as `passage` with a `File/Language/Lines` header prepended to the embedded text only → store in `code_chunk` (vector + generated `tsvector`). **Answering:** embed question as `query` → vector top-20 + full-text top-20 → Reciprocal Rank Fusion (k=60) → top 8, merge adjacent ranges → prompt with numbered, line-numbered chunks → stream answer → parse and validate every `[path:start-end]` citation against retrieved chunks → valid ones become GitHub links, invalid ones are marked unverified.

## Package layout
```
src/main/java/dev/repopilot/
  config/     Security, executor, @ConfigurationProperties records (NVIDIA, GitHub, indexing)
  auth/       user upsert on OAuth login
  github/     GitHubClient, tarball download/extract
  indexing/   IndexingService, FileFilter, LineWindowChunker, JavaAstChunker, MarkdownChunker
  llm/        NvidiaChatClient, NvidiaEmbeddingClient, DTOs
  retrieval/  HybridRetriever, ReciprocalRankFusion, ChunkRepository
  chat/       AskService, PromptBuilder, CitationParser, CitationValidator, ChatController
  repo/       repository entity/service/controller
  common/     errors (ProblemDetail), utils
src/main/resources/prompts/answer.txt   system prompt
src/test/resources/fixture-repo/         small multi-language repo for tests/eval
```

## Commands
- Start DB: `docker compose up -d db`
- Run app: `./mvnw spring-boot:run` (needs env vars from `.env`)
- All tests: `./mvnw verify`
- Single test: `./mvnw test -Dtest=ClassName`
- Frontend dev: `cd frontend && npm run dev` (proxy `/api`, `/oauth2`, `/login` to :8080)
- Full stack: `docker compose up --build`

## Environment variables
`GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`, `NVIDIA_API_KEY`, `NVIDIA_CHAT_MODEL`, `NVIDIA_EMBEDDING_MODEL`, `NVIDIA_EMBEDDING_DIMENSIONS`, `DB_URL`, `DB_USER`, `DB_PASSWORD`. Documented in `.env.example`. `.env` is git-ignored.

## Code conventions
- Java records for DTOs and config properties; constructor injection; no Lombok; no field injection
- Small focused classes; no speculative abstractions or interfaces with one implementation unless needed for testing
- Errors via `@RestControllerAdvice` returning RFC 7807 `ProblemDetail`
- Every `/api/repos/{id}/**` endpoint checks ownership and returns 404 for other users' repos
- Never log or return GitHub tokens or the NVIDIA key
- Log timing per pipeline stage (download, chunk, embed, retrieve, generate)

## Testing rules
- Unit tests must not call real NVIDIA or GitHub APIs — use WireMock or stubs. Only the `@Disabled` smoke test hits the real NVIDIA API
- Chunker tests must assert exact line numbers: first/last line, no trailing newline, CRLF endings, long methods
- Citation parser/validator, RRF and prompt formatting each have unit tests
- Integration tests use Testcontainers with `pgvector/pgvector:pg16`

## Working rules
- Keep `PLAN.md` as a checklist and tick items as they're done
- Run the relevant tests after each meaningful change; don't claim something works without running it
- Commit at the end of each phase with a clear message
- If something in the spec is wrong (model name, library API), choose the simplest correct alternative, record it in README "Decisions", continue
- When you need something from the user (credentials, a decision), ask in one short message
