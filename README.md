# RepoPilot

**Ask plain-English questions about a GitHub repository and get answers that cite the exact file and line range they rely on.**

Sign in with GitHub, pick a repo (public or private), and RepoPilot indexes it in the background. Ask "how are requests without a token rejected?" and the answer streams in with citations like `JwtFilter.java:34-37`. Each one is checked against the code that was actually retrieved, then linked to those lines on GitHub at the indexed commit. Citations that can't be verified are flagged, not hidden.

Java 21 · Spring Boot 3.5 · PostgreSQL 16 + pgvector · NVIDIA NIM (OpenAI-compatible) · React + TypeScript · Testcontainers

| Repositories | Chat with verified citations |
|---|---|
| ![Repository list with live indexing progress](docs/screenshots/repos.png) | ![Streamed answer with citation chips and sources](docs/screenshots/chat.png) |

<sub>Screenshot placeholders: add `docs/screenshots/repos.png` and `chat.png` (a GIF of a streamed answer works well).</sub>

## Features

- **GitHub sign-in** (OAuth2, scopes `read:user repo`); lists your public and private repos.
- **One-click background indexing** with live status and progress: `QUEUED → DOWNLOADING → CHUNKING → EMBEDDING → READY | FAILED`. Re-indexing is skipped when the head commit hasn't changed.
- **Code-aware chunking**: Java is split along class and method boundaries with JavaParser, Markdown along headings, everything else into 60-line windows that prefer natural breaks.
- **Hybrid retrieval**: pgvector HNSW similarity and PostgreSQL full-text search, fused with Reciprocal Rank Fusion.
- **Streamed answers** (SSE) rendered as Markdown with syntax highlighting.
- **Verified citations**: every `[path:start-end]` is checked against the retrieved chunks. Verified ones become GitHub links at the indexed commit; the rest are marked unverified.
- **Chat history per repo**, with follow-up questions rewritten into standalone ones for retrieval.

## How it works

### Indexing

```mermaid
flowchart LR
    A[POST /api/repos] --> B[GitHub API:<br/>default branch + head SHA]
    B -->|SHA unchanged and READY| Z[skip]
    B --> C[Download tarball at SHA<br/>stream-extract to temp dir]
    C --> D[FileFilter<br/>dirs, lock/minified/binary, 500 KB, 2,000 files]
    D --> E{Language}
    E -->|Java| F[JavaAstChunker<br/>methods/classes via JavaParser]
    E -->|Markdown| G[MarkdownChunker<br/>heading sections]
    E -->|other| H[LineWindowChunker<br/>60 lines, 10 overlap]
    F & G & H --> I[Embed as input_type=passage<br/>batches of 32, retry + rate limit]
    I --> J[(code_chunk<br/>vector 1024 HNSW + tsvector GIN)]
```

Every chunk keeps `path`, `startLine` and `endLine` (1-based, inclusive). The embedded text gets a small `File / Language / Lines` header; the stored content is exactly the source lines, so citations map straight back to the file.

### Answering

```mermaid
sequenceDiagram
    participant UI as React UI
    participant API as Spring Boot
    participant DB as Postgres + pgvector
    participant NV as NVIDIA NIM
    UI->>API: POST /api/repos/{id}/ask {question}
    API->>NV: (follow-up only) rewrite to standalone question
    API->>NV: embed question (input_type=query)
    API->>DB: vector top-20 (cosine, HNSW)
    API->>DB: full-text top-20 (websearch_to_tsquery + ts_rank)
    API->>API: RRF k=60 → top 8 → merge adjacent ranges
    API->>NV: chat/completions stream=true<br/>numbered, line-numbered context
    loop tokens
        NV-->>API: data: {delta}
        API-->>UI: event: token
    end
    API->>API: parse + validate [path:start-end]
    API-->>UI: event: citations (GitHub URLs / unverified)
    API->>DB: save question, answer, citations (jsonb)
    API-->>UI: event: done
```

## Design decisions

**Hybrid search fused with Reciprocal Rank Fusion.** Embeddings are good at "how is login protected?" but weak on exact identifiers like `BULK_THRESHOLD`; full-text search is the opposite. RepoPilot runs both and fuses the rankings with RRF (`score = Σ 1/(60 + rank)`). RRF only needs ranks, so cosine distances and `ts_rank` scores never have to be put on one scale, and a chunk ranked fairly high by both beats one ranked first by only one. The [evaluation](#evaluation) reports each method separately: on its natural-language questions hybrid search does not beat vector-only, and it explains why.

**AST-aware chunking for Java.** Fixed line windows cut methods in half, so the model sees half a function and the citation points at the wrong lines. The Java chunker cuts on method, constructor and nested-class boundaries (Javadoc included), packs small neighbours such as fields and getters into one chunk, and falls back to line windows for methods over 150 lines or files that don't parse.

**Asymmetric embeddings.** The embedding model is a retrieval model with separate modes: chunks are embedded with `input_type: "passage"`, questions with `input_type: "query"`. Mixing them up quietly hurts recall, so each mode has its own client method and tests that assert the request body.

**Citation validation.** The prompt asks for `[path:start-end]` after every claim, using the narrowest range inside a provided block, and the context blocks carry real line numbers. After streaming, every citation is parsed and checked: its file must be a retrieved file, and its whole range must sit inside one retrieved chunk. Verified citations become `https://github.com/{owner}/{repo}/blob/{sha}/{path}#L{start}-L{end}` links pinned to the indexed commit, so they don't drift as the branch moves. The rest are shown as unverified.

## Decisions

Choices that differ from the original spec, or that weren't obvious:

- **Chat model `nvidia/nemotron-3.5-lightning-30b-a3b` (reasoning off).** The spec's `meta/llama-3.3-70b-instruct` returns HTTP 410 (end of life 2026-08-26). Nemotron Lightning answered in ~0.6 s with `chat_template_kwargs.enable_thinking=false`; `mistralai/mistral-large-4-1t-a52b` also works but took ~14 s. Override with `NVIDIA_CHAT_MODEL`; set `NVIDIA_CHAT_DISABLE_THINKING=false` for models that reject the flag.
- **Embedding model `nvidia/nemotron-3.5-embed-1b` at 1024 dims.** The spec's `nvidia/nv-embedqa-e5-v5` returns HTTP 410 (end of life 2026-08-25). Nemotron Embed accepts `input_type` `passage`/`query` and a `dimensions` parameter, so the schema stays `vector(1024)`.
- **DB published on host port 5433**, not 5432, so it doesn't collide with other local Postgres instances. Override with `DB_PORT`.
- **Extra column `repository.chunks_embedded` (Flyway V2).** The spec's schema tracks files but not embedding progress, and embedding is the slowest stage, so the progress bar needs it. Progress is 0-5% downloading, 5-30% chunking (by files), 30-100% embedding (by chunks).
- **NVIDIA client uses HTTP/1.1.** The JDK client's HTTP/2 upgrade over plain HTTP breaks POSTs to some servers (seen with WireMock); HTTPS to NVIDIA is unaffected and SSE streams the same over HTTP/1.1.
- **Small chunks are packed.** The Java and Markdown chunkers cut on methods/headings, then pack adjacent small pieces up to the 60-line window, so a class's fields and getters share one chunk while a large method gets its own.
- **Keyword half of hybrid search ORs the question's terms.** `websearch_to_tsquery` ANDs words, so "how does the filter validate tokens" would match almost nothing; stopwords are dropped and the remaining identifiers are joined with `or` before ranking with `ts_rank`.
- **Iterative HNSW scan.** Filtering a global HNSW index by `repository_id` can return fewer than 20 rows once many repos are indexed; `SET LOCAL hnsw.iterative_scan = relaxed_order` (pgvector 0.8) keeps scanning, and results are re-sorted by distance.
- **Citations may use a unique file-name suffix.** Models often write `[JwtFilter.java:42-45]`; the validator resolves that to the full path only if exactly one retrieved file matches at a `/` boundary, otherwise it is unverified. A range must lie inside a single retrieved chunk.
- **Follow-up rewriting (stretch, done).** With history present, one short non-streaming call rewrites the question into a standalone one for retrieval only; the model still answers the original wording. Any failure falls back to the original question.
- **Per-user rate limit on `/ask` (stretch, done):** 10 questions/minute, in memory (single instance).
- **Hash routes in the SPA** (`#/chat/42`), so Spring needs no fallback controller for client-side routes.
- **Embedding batches rejected by NVIDIA's content screening (HTTP 422) are split in half and retried**, so one flagged chunk is skipped instead of failing the repository. 400/422 error details from NVIDIA are surfaced in the error message.
- **The tarball is streamed straight into the extractor**, which strips the top-level folder and rejects path traversal, symlinks/devices and oversized files. Commons Compress reports symlinks as files, so the extractor checks entry types itself.

## Run it locally

### Prerequisites

- Java 21, Docker. Node is not required: the Maven build downloads its own.
- A **GitHub OAuth app** (GitHub → Settings → Developer settings → OAuth Apps → New): homepage `http://localhost:8080`, callback **`http://localhost:8080/login/oauth2/code/github`**.
- An **NVIDIA API key** from [build.nvidia.com](https://build.nvidia.com) (the free tier works; RepoPilot rate-limits itself to 40 requests/minute).
- Port 8080 free: GitHub only redirects to the registered callback. Stop anything else on 8080 first, for example `docker stop <container>`.

### Option A: Docker Compose (everything)

```bash
cp .env.example .env        # fill in GITHUB_CLIENT_ID, GITHUB_CLIENT_SECRET, NVIDIA_API_KEY
docker compose up --build   # app on http://localhost:8080, Postgres on localhost:5433
```

### Option B: from source

```bash
cp .env.example .env        # fill in the three secrets
docker compose up -d db     # pgvector on localhost:5433
./mvnw spring-boot:run      # builds the frontend too; open http://localhost:8080
```

For frontend work, run `cd frontend && npm install && npm run dev` (Vite on :5173, proxying `/api`, `/oauth2` and `/login` to :8080). Add `-Dskip.frontend=true` to Maven commands to skip the npm build.

### Configuration

| Variable | Purpose | Default |
|---|---|---|
| `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET` | GitHub OAuth app | required |
| `NVIDIA_API_KEY` | NVIDIA API key | required |
| `NVIDIA_CHAT_MODEL` | Chat model | `nvidia/nemotron-3.5-lightning-30b-a3b` |
| `NVIDIA_EMBEDDING_MODEL` | Embedding model | `nvidia/nemotron-3.5-embed-1b` |
| `NVIDIA_EMBEDDING_DIMENSIONS` | Must match `vector(N)` in the Flyway migration (≤ 2000 for HNSW) | `1024` |
| `NVIDIA_CHAT_DISABLE_THINKING` | Send `enable_thinking=false` (Nemotron reasoning models) | `true` |
| `NVIDIA_REQUESTS_PER_MINUTE` | Client-side rate limit | `40` |
| `DB_URL`, `DB_USER`, `DB_PASSWORD` | PostgreSQL | `jdbc:postgresql://localhost:5433/repopilot`, `repopilot`, `repopilot` |

`.env` is git-ignored and loaded automatically by the app and by Compose.

## API

All `/api/**` endpoints need a session (GitHub login); requests that change data need the `X-XSRF-TOKEN` header (cookie CSRF). Errors are RFC 7807 `ProblemDetail`. `/api/repos/{id}/**` returns 404 for repositories owned by someone else.

| Method | Path | Purpose |
|---|---|---|
| GET | `/api/me` | Current user |
| GET | `/api/github/repos` | Your GitHub repos, each with its index status |
| POST | `/api/repos` | `{owner, name}` → start indexing (202), or 200 if already indexed at head |
| GET | `/api/repos` | Indexed repos |
| GET | `/api/repos/{id}` | Status and progress |
| DELETE | `/api/repos/{id}` | Delete the index and its chat history |
| POST | `/api/repos/{id}/ask` | `{question}` → SSE: `token`*, one `citations`, `done` (or `error`) |
| GET | `/api/repos/{id}/messages` | Chat history with citations |
| POST | `/api/logout` | End the session |
| GET | `/actuator/health` | Liveness/readiness (incl. database) |

## Evaluation

Two hand-labelled sets of 10 questions, each mapped to the file(s) that answer it ([`src/test/resources/eval/`](src/test/resources/eval)). [`RetrievalEvaluation`](src/test/java/dev/repopilot/eval/RetrievalEvaluation.java) indexes each set through the real pipeline: Postgres in Testcontainers, and the **real NVIDIA embedding and chat models**. Only the GitHub download is stubbed. For each question it measures retrieval with each method on its own, then generates an answer and validates its citations.

| Dataset | Files | Chunks | Vector hit@8 | Keyword hit@8 | **Hybrid hit@8** | Hybrid MRR@8 | Citation validity | Grounded answers |
|---|---|---|---|---|---|---|---|---|
| fixture-repo (shop backend: Java, Python, Markdown) | 11 | 14 | 100% | 100% | **100%** | 0.90 | 100% (12/12) | 90% |
| repopilot-self (this repo's `src/main`) | 56 | 88 | 100% | 90% | **90%** | 0.85 | 100% (8/8) | 70% |

<sub>One run on 2026-12-08, `nemotron-3.5-lightning-30b-a3b` + `nemotron-3.5-embed-1b`, temperature 0.1. Per-question results: [eval/results.md](eval/results.md).</sub>

- **hit@8**: an expected file is among the top 8 retrieved chunks. **MRR@8**: mean of 1/rank of the first chunk from an expected file.
- **Citation validity**: share of `[path:start-end]` citations whose range lies inside a retrieved chunk.
- **Grounded answers**: answers with at least one verified citation into an expected file.

What the numbers say:

- **Retrieval finds the right file for 19 of 20 questions** (hybrid), usually at rank 1. The miss ("Which files and folders are skipped when a repository is indexed?") is a case where generic words like *files* and *indexed* matched many chunks in full-text search and pushed `FileFilter.java`, which vector search ranked highly, out of the fused top 8. On these small, natural-language sets **hybrid search does not beat vector-only** (20/20). The keyword half is there for identifier-heavy questions (`BULK_THRESHOLD`, `JwtFilter`), which these sets don't stress. A larger set with identifier queries is future work.
- **Every citation the model produced was verified** (20/20).
- **The prompt mattered more than retrieval.** The first prompt stated the citation rule once, and the model usually cited in its own style (`` `HybridRetriever.java:49-55` ``, "lines 58-87 of …", `[1:28-37]`), so only 10% of answers on repopilot-self had a verifiable citation. Adding an example answer, listing the forbidden formats, and repeating the rule after the question raised grounded answers to 70% (fixture: 80% → 90%) with retrieval unchanged. The first run is kept in [eval/results-v1-prompt.md](eval/results-v1-prompt.md).
- **NVIDIA screens embedding inputs.** Two chunks of this repo (`NvidiaChatClient.java`) were rejected with HTTP 422 *"input rejected by content safety screening"*, which failed the whole batch. The indexer now splits a rejected batch in half and retries each half, so only the flagged chunks are skipped.

Run it yourself (needs `NVIDIA_API_KEY`; about 2 minutes on the free tier):

```bash
./mvnw test -Dtest=RetrievalEvaluation -Deval=true -Dskip.frontend=true
```

## Testing

```bash
./mvnw verify                      # all tests (Docker needed for Testcontainers)
./mvnw test -Dtest=CitationTest    # a single class
```

- **Chunkers**: exact line-number assertions for files without a trailing newline, CRLF endings, long methods, unparseable Java, fenced code in Markdown.
- **Retrieval and answers**: RRF scores and ordering, range merging, exact prompt formatting, citation parsing and validation.
- **HTTP clients**: WireMock for GitHub (paging, errors, tarball through a redirect) and NVIDIA (batching, `passage`/`query`, retry on 429/5xx, SSE parsing).
- **Integration**: Testcontainers with `pgvector/pgvector:pg16`. They index the fixture repo end to end, run real hybrid search, stream `/ask` over SSE, and check ownership (another user's repo is 404), CSRF and status codes.
- **Live checks (opt-in)**: `NvidiaSmokeTest` (disabled by default) and `RetrievalEvaluation` (`-Deval=true`) call the real NVIDIA API.

CI (GitHub Actions) runs `./mvnw verify` and builds the Docker image on every push and pull request.

## Project layout

```
src/main/java/dev/repopilot/
  auth/       OAuth user upsert, /api/me
  chat/       AskService, PromptBuilder, CitationParser/Validator, QueryRewriter, ChatController
  common/     ProblemDetail error handling
  config/     security, executors, @ConfigurationProperties records
  github/     GitHubClient, TarballExtractor, /api/github/repos
  indexing/   FileFilter, chunkers, IndexingService
  llm/        NVIDIA chat + embedding clients, retry and rate limiting
  repo/       repository status, /api/repos
  retrieval/  HybridRetriever, ReciprocalRankFusion, ChunkRepository
src/main/resources/prompts/answer.txt   system prompt
src/test/resources/fixture-repo/        multi-language test repo
src/test/resources/eval/                labelled evaluation questions
frontend/                               React + TypeScript + Vite
```

## Limitations

- Indexes the default branch only, and only the first 2,000 eligible files (configurable).
- Job state, the `/ask` rate limit and OAuth tokens live in memory, so it is meant to run as a single instance. Jobs interrupted by a restart are marked `FAILED`.
- Only Java gets AST-aware chunking; other languages use line windows.
- The evaluation sets are small (10 questions each) and hand-labelled by the author. They catch regressions, but they are not a benchmark.
- Free-tier NVIDIA rate limits make indexing large repositories slow (about 32 chunks per request, 40 requests per minute).

## Future work

- Re-index automatically from GitHub push webhooks.
- Add a reranker (for example an NVIDIA reranking NIM) over the fused top 20.
- Search across several repositories at once.
- AST chunking for more languages (tree-sitter).
- A snippet side panel showing the cited lines inline.
