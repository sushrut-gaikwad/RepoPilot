import { useCallback, useEffect, useMemo, useState } from "react";
import { api, inProgress, type GitHubRepo, type Repo } from "../api";

const STATUS_LABEL: Record<Repo["status"], string> = {
  QUEUED: "Queued",
  DOWNLOADING: "Downloading",
  CHUNKING: "Chunking",
  EMBEDDING: "Embedding",
  READY: "Ready",
  FAILED: "Failed",
};

function timeAgo(iso: string | null): string {
  if (!iso) return "";
  const s = (Date.now() - new Date(iso).getTime()) / 1000;
  if (s < 3600) return `${Math.max(1, Math.round(s / 60))}m ago`;
  if (s < 86400) return `${Math.round(s / 3600)}h ago`;
  return `${Math.round(s / 86400)}d ago`;
}

export default function Repos() {
  const [github, setGithub] = useState<GitHubRepo[] | null>(null);
  const [indexed, setIndexed] = useState<Repo[]>([]);
  const [query, setQuery] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState<string | null>(null);

  const refreshIndexed = useCallback(() => api.repos().then(setIndexed).catch((e) => setError(e.message)), []);

  useEffect(() => {
    api.githubRepos().then(setGithub).catch((e) => setError(e.message));
    refreshIndexed();
  }, [refreshIndexed]);

  // Poll every 2 s while any index is in progress
  const anyRunning = indexed.some((r) => inProgress(r.status));
  useEffect(() => {
    if (!anyRunning) return;
    const t = setInterval(refreshIndexed, 2000);
    return () => clearInterval(t);
  }, [anyRunning, refreshIndexed]);

  const byName = useMemo(() => new Map(indexed.map((r) => [r.fullName.toLowerCase(), r])), [indexed]);

  const rows = useMemo(() => {
    const q = query.trim().toLowerCase();
    return (github ?? []).filter(
      (g) => !q || g.fullName.toLowerCase().includes(q) || (g.description ?? "").toLowerCase().includes(q),
    );
  }, [github, query]);

  const startIndex = async (owner: string, name: string) => {
    setBusy(`${owner}/${name}`);
    setError(null);
    try {
      await api.index(owner, name);
      await refreshIndexed();
    } catch (e) {
      setError((e as Error).message);
    } finally {
      setBusy(null);
    }
  };

  const remove = async (repo: Repo) => {
    if (!confirm(`Delete the index and chat history for ${repo.fullName}?`)) return;
    try {
      await api.deleteRepo(repo.id);
      await refreshIndexed();
    } catch (e) {
      setError((e as Error).message);
    }
  };

  return (
    <div className="page">
      <div className="page-head">
        <h2>Your repositories</h2>
        <input
          className="search"
          placeholder="Search repositories…"
          value={query}
          onChange={(e) => setQuery(e.target.value)}
          autoFocus
        />
      </div>
      {error && <div className="alert">{error}</div>}
      {github === null && !error && <div className="muted">Loading repositories from GitHub…</div>}
      {github !== null && rows.length === 0 && <div className="muted">No repositories match “{query}”.</div>}
      <ul className="repo-list">
        {rows.map((g) => {
          const repo = byName.get(g.fullName.toLowerCase());
          const key = g.fullName;
          return (
            <li key={key} className="repo-row">
              <div className="repo-info">
                <div className="repo-name">
                  {repo?.status === "READY" ? <a href={`#/chat/${repo.id}`}>{g.fullName}</a> : g.fullName}
                  {g.isPrivate && <span className="badge">Private</span>}
                </div>
                {g.description && <div className="repo-desc">{g.description}</div>}
                <div className="repo-meta">
                  {g.language && <span>{g.language}</span>}
                  {g.updatedAt && <span>Updated {timeAgo(g.updatedAt)}</span>}
                  {repo?.commitSha && repo.status === "READY" && (
                    <span>
                      Indexed at <code>{repo.commitSha.slice(0, 7)}</code>, {repo.chunksTotal} chunks
                    </span>
                  )}
                </div>
                {repo && inProgress(repo.status) && (
                  <div className="progress-wrap" title={`${repo.progress}%`}>
                    <div className="progress">
                      <div className="progress-bar" style={{ width: `${repo.progress}%` }} />
                    </div>
                    <span className="progress-label">
                      {STATUS_LABEL[repo.status]}
                      {repo.status === "CHUNKING" && repo.filesTotal > 0 && ` ${repo.filesProcessed}/${repo.filesTotal} files`}
                      {repo.status === "EMBEDDING" && ` ${repo.chunksEmbedded}/${repo.chunksTotal} chunks`}
                      {" · "}
                      {repo.progress}%
                    </span>
                  </div>
                )}
                {repo?.status === "FAILED" && <div className="error-text">Indexing failed: {repo.error}</div>}
              </div>
              <div className="repo-actions">
                {!repo && (
                  <button className="button primary" disabled={busy === key} onClick={() => startIndex(g.owner, g.name)}>
                    {busy === key ? "Starting…" : "Index"}
                  </button>
                )}
                {repo?.status === "READY" && (
                  <>
                    <a className="button primary" href={`#/chat/${repo.id}`}>
                      Chat
                    </a>
                    <button className="button" disabled={busy === key} onClick={() => startIndex(g.owner, g.name)}
                            title="Re-index if the default branch has new commits">
                      Re-index
                    </button>
                  </>
                )}
                {repo?.status === "FAILED" && (
                  <button className="button" disabled={busy === key} onClick={() => startIndex(g.owner, g.name)}>
                    Retry
                  </button>
                )}
                {repo && inProgress(repo.status) && <span className={`status status-${repo.status.toLowerCase()}`}>{STATUS_LABEL[repo.status]}</span>}
                {repo && !inProgress(repo.status) && (
                  <button className="button ghost" onClick={() => remove(repo)} title="Delete index">
                    Delete
                  </button>
                )}
              </div>
            </li>
          );
        })}
      </ul>
    </div>
  );
}
