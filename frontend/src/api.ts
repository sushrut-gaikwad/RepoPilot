// Typed client for the RepoPilot REST API.

export type RepoStatus = "QUEUED" | "DOWNLOADING" | "CHUNKING" | "EMBEDDING" | "READY" | "FAILED";

export interface Me {
  id: number;
  login: string;
  avatarUrl: string | null;
}

export interface GitHubRepo {
  owner: string;
  name: string;
  fullName: string;
  isPrivate: boolean;
  description: string | null;
  language: string | null;
  defaultBranch: string;
  updatedAt: string | null;
  index: { id: number; status: RepoStatus; commitSha: string | null } | null;
}

export interface Repo {
  id: number;
  owner: string;
  name: string;
  fullName: string;
  defaultBranch: string | null;
  commitSha: string | null;
  status: RepoStatus;
  progress: number;
  filesTotal: number;
  filesProcessed: number;
  chunksTotal: number;
  chunksEmbedded: number;
  error: string | null;
  indexedAt: string | null;
}

export interface Citation {
  raw: string;
  path: string;
  startLine: number;
  endLine: number;
  verified: boolean;
  url: string | null;
}

export interface Message {
  id: number;
  role: "user" | "assistant";
  content: string;
  citations: Citation[];
  createdAt: string;
}

export class ApiError extends Error {
  constructor(public status: number, message: string) {
    super(message);
  }
}

export const inProgress = (s: RepoStatus) => s !== "READY" && s !== "FAILED";

/** Spring sets XSRF-TOKEN as a readable cookie; state-changing requests echo it in X-XSRF-TOKEN. */
function csrfHeader(): Record<string, string> {
  const match = document.cookie.match(/(?:^|;\s*)XSRF-TOKEN=([^;]+)/);
  return match ? { "X-XSRF-TOKEN": decodeURIComponent(match[1]) } : {};
}

async function request<T>(method: string, url: string, body?: unknown): Promise<T> {
  const res = await fetch(url, {
    method,
    credentials: "same-origin",
    headers: {
      Accept: "application/json",
      ...(body !== undefined ? { "Content-Type": "application/json" } : {}),
      ...(method !== "GET" ? csrfHeader() : {}),
    },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  if (!res.ok) {
    throw await toError(res);
  }
  if (res.status === 204) {
    return undefined as T;
  }
  return (await res.json()) as T;
}

/** Reads an RFC 7807 ProblemDetail body when there is one. */
async function toError(res: Response): Promise<ApiError> {
  let message = `Request failed (HTTP ${res.status})`;
  try {
    const problem = await res.json();
    message = problem.detail || problem.title || message;
  } catch {
    /* not JSON */
  }
  return new ApiError(res.status, message);
}

export const api = {
  me: () => request<Me>("GET", "/api/me"),
  logout: () => request<void>("POST", "/api/logout"),
  githubRepos: () => request<GitHubRepo[]>("GET", "/api/github/repos"),
  repos: () => request<Repo[]>("GET", "/api/repos"),
  repo: (id: number) => request<Repo>("GET", `/api/repos/${id}`),
  index: (owner: string, name: string) => request<Repo>("POST", "/api/repos", { owner, name }),
  deleteRepo: (id: number) => request<void>("DELETE", `/api/repos/${id}`),
  messages: (id: number) => request<Message[]>("GET", `/api/repos/${id}/messages`),
};

export interface AskHandlers {
  onToken: (text: string) => void;
  onCitations: (citations: Citation[]) => void;
  onDone: (messageId: number) => void;
  onError: (message: string) => void;
}

/**
 * POSTs a question and reads the SSE response with fetch + a stream reader (EventSource can't POST).
 * Events: token {text}, citations {citations}, done {messageId}, error {message}.
 */
export async function ask(repoId: number, question: string, handlers: AskHandlers, signal?: AbortSignal) {
  const res = await fetch(`/api/repos/${repoId}/ask`, {
    method: "POST",
    credentials: "same-origin",
    headers: { "Content-Type": "application/json", Accept: "text/event-stream", ...csrfHeader() },
    body: JSON.stringify({ question }),
    signal,
  });
  if (!res.ok || !res.body) {
    throw await toError(res);
  }
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = "";
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += value.replace(/\r\n/g, "\n");
    let sep: number;
    while ((sep = buffer.indexOf("\n\n")) >= 0) {
      dispatch(buffer.slice(0, sep), handlers);
      buffer = buffer.slice(sep + 2);
    }
  }
  if (buffer.trim()) dispatch(buffer, handlers);
}

function dispatch(block: string, h: AskHandlers) {
  let event = "message";
  const data: string[] = [];
  for (const line of block.split("\n")) {
    if (line.startsWith("event:")) event = line.slice(6).trim();
    else if (line.startsWith("data:")) data.push(line.slice(5).replace(/^ /, ""));
  }
  if (data.length === 0) return;
  const payload = JSON.parse(data.join("\n"));
  switch (event) {
    case "token":
      h.onToken(payload.text);
      break;
    case "citations":
      h.onCitations(payload.citations);
      break;
    case "done":
      h.onDone(payload.messageId);
      break;
    case "error":
      h.onError(payload.message);
      break;
  }
}
