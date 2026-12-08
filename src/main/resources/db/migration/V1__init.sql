CREATE EXTENSION IF NOT EXISTS vector;

CREATE TABLE app_user (
    id          BIGSERIAL PRIMARY KEY,
    github_id   BIGINT       NOT NULL UNIQUE,
    login       VARCHAR(255) NOT NULL,
    avatar_url  TEXT,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TABLE repository (
    id               BIGSERIAL PRIMARY KEY,
    user_id          BIGINT       NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    owner            VARCHAR(255) NOT NULL,
    name             VARCHAR(255) NOT NULL,
    default_branch   VARCHAR(255),
    commit_sha       VARCHAR(64),
    status           VARCHAR(32)  NOT NULL,
    files_total      INT          NOT NULL DEFAULT 0,
    files_processed  INT          NOT NULL DEFAULT 0,
    chunks_total     INT          NOT NULL DEFAULT 0,
    error            TEXT,
    indexed_at       TIMESTAMPTZ,
    UNIQUE (user_id, owner, name)
);

-- Dimension must match NVIDIA_EMBEDDING_DIMENSIONS (default 1024; HNSW supports <= 2000).
CREATE TABLE code_chunk (
    id             BIGSERIAL PRIMARY KEY,
    repository_id  BIGINT       NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
    path           TEXT         NOT NULL,
    language       VARCHAR(32)  NOT NULL,
    start_line     INT          NOT NULL,
    end_line       INT          NOT NULL,
    content        TEXT         NOT NULL,
    embedding      vector(1024) NOT NULL,
    content_tsv    tsvector GENERATED ALWAYS AS (to_tsvector('simple', content)) STORED,
    CHECK (start_line >= 1 AND end_line >= start_line)
);

CREATE INDEX code_chunk_embedding_hnsw ON code_chunk USING hnsw (embedding vector_cosine_ops);
CREATE INDEX code_chunk_content_tsv_gin ON code_chunk USING gin (content_tsv);
CREATE INDEX code_chunk_repository_id ON code_chunk (repository_id);

CREATE TABLE chat_message (
    id             BIGSERIAL PRIMARY KEY,
    repository_id  BIGINT      NOT NULL REFERENCES repository (id) ON DELETE CASCADE,
    user_id        BIGINT      NOT NULL REFERENCES app_user (id) ON DELETE CASCADE,
    role           VARCHAR(16) NOT NULL,
    content        TEXT        NOT NULL,
    citations      JSONB,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX chat_message_repo_created ON chat_message (repository_id, created_at);
