import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from "react";
import { api, ask, type Citation, type Message, type Repo } from "../api";
import Answer from "../components/Answer";

interface Turn {
  key: string;
  role: "user" | "assistant";
  content: string;
  citations: Citation[] | null; // null while streaming
  error?: string;
}

const SUGGESTIONS = [
  "What does this project do, and how is it structured?",
  "Where is authentication handled?",
  "How is the application configured?",
];

const toTurn = (m: Message): Turn => ({
  key: `m${m.id}`,
  role: m.role,
  content: m.content,
  citations: m.citations ?? [],
});

export default function Chat({ repoId }: { repoId: number }) {
  const [repo, setRepo] = useState<Repo | null>(null);
  const [turns, setTurns] = useState<Turn[]>([]);
  const [input, setInput] = useState("");
  const [streaming, setStreaming] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const bottom = useRef<HTMLDivElement>(null);
  const abort = useRef<AbortController | null>(null);

  useEffect(() => {
    setError(null);
    Promise.all([api.repo(repoId), api.messages(repoId)])
      .then(([r, msgs]) => {
        setRepo(r);
        setTurns(msgs.map(toTurn));
      })
      .catch((e) => setError(e.message));
    return () => abort.current?.abort();
  }, [repoId]);

  useEffect(() => {
    bottom.current?.scrollIntoView({ behavior: "smooth", block: "end" });
  }, [turns]);

  const updateLast = (fn: (t: Turn) => Turn) =>
    setTurns((ts) => (ts.length === 0 ? ts : [...ts.slice(0, -1), fn(ts[ts.length - 1])]));

  const send = async (question: string) => {
    const q = question.trim();
    if (!q || streaming) return;
    setInput("");
    setStreaming(true);
    const stamp = Date.now();
    setTurns((ts) => [
      ...ts,
      { key: `u${stamp}`, role: "user", content: q, citations: [] },
      { key: `a${stamp}`, role: "assistant", content: "", citations: null },
    ]);
    abort.current = new AbortController();
    try {
      await ask(
        repoId,
        q,
        {
          onToken: (text) => updateLast((t) => ({ ...t, content: t.content + text })),
          onCitations: (citations) => updateLast((t) => ({ ...t, citations })),
          onDone: (id) => updateLast((t) => ({ ...t, key: `m${id}`, citations: t.citations ?? [] })),
          onError: (message) => updateLast((t) => ({ ...t, citations: [], error: message })),
        },
        abort.current.signal,
      );
    } catch (e) {
      if ((e as Error).name !== "AbortError") {
        updateLast((t) => ({ ...t, citations: [], error: (e as Error).message }));
      }
    } finally {
      setStreaming(false);
    }
  };

  const onSubmit = (e: FormEvent) => {
    e.preventDefault();
    send(input);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key === "Enter" && !e.shiftKey) {
      e.preventDefault();
      send(input);
    }
  };

  if (error) {
    return (
      <div className="page">
        <a href="#/">← Repositories</a>
        <div className="alert">{error}</div>
      </div>
    );
  }
  if (!repo) return <div className="center muted">Loading…</div>;

  const shaUrl = repo.commitSha ? `https://github.com/${repo.owner}/${repo.name}/tree/${repo.commitSha}` : null;

  return (
    <div className="chat">
      <div className="chat-head">
        <a href="#/" className="back">
          ← Repositories
        </a>
        <div className="chat-title">
          <strong>{repo.fullName}</strong>
          {shaUrl && (
            <a href={shaUrl} target="_blank" rel="noreferrer" className="muted sha">
              @{repo.commitSha!.slice(0, 7)}
            </a>
          )}
        </div>
      </div>

      <div className="messages">
        {turns.length === 0 && (
          <div className="empty">
            <p className="muted">Ask anything about {repo.fullName}. Answers cite the exact lines they use.</p>
            <div className="suggestions">
              {SUGGESTIONS.map((s) => (
                <button key={s} className="suggestion" onClick={() => send(s)} disabled={repo.status !== "READY"}>
                  {s}
                </button>
              ))}
            </div>
          </div>
        )}
        {turns.map((t, i) =>
          t.role === "user" ? (
            <div key={t.key} className="bubble user">
              {t.content}
            </div>
          ) : (
            <div key={t.key} className="bubble assistant">
              {t.content ? (
                <Answer content={t.content} citations={t.citations} />
              ) : (
                !t.error && <span className="typing">Searching the code…</span>
              )}
              {streaming && i === turns.length - 1 && t.content && <span className="cursor" />}
              {t.error && <div className="error-text">{t.error}</div>}
            </div>
          ),
        )}
        <div ref={bottom} />
      </div>

      <form className="composer" onSubmit={onSubmit}>
        <textarea
          value={input}
          onChange={(e) => setInput(e.target.value)}
          onKeyDown={onKeyDown}
          placeholder={repo.status === "READY" ? "Ask a question about the code…" : `Repository is ${repo.status.toLowerCase()}…`}
          rows={2}
          maxLength={2000}
          disabled={repo.status !== "READY"}
        />
        <button className="button primary" type="submit" disabled={streaming || !input.trim() || repo.status !== "READY"}>
          {streaming ? "Answering…" : "Ask"}
        </button>
      </form>
    </div>
  );
}
