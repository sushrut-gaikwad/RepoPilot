import { memo, useMemo } from "react";
import ReactMarkdown from "react-markdown";
import remarkGfm from "remark-gfm";
import rehypeHighlight from "rehype-highlight";
import type { Citation } from "../api";
import { basename, CITE_PREFIX, linkCitations } from "../citations";

interface Props {
  content: string;
  /** null while streaming: chips render as pending until the server has validated them. */
  citations: Citation[] | null;
}

/** Streamed Markdown answer with syntax highlighting and clickable citation chips, plus a Sources list. */
function Answer({ content, citations }: Props) {
  const byKey = useMemo(() => new Map((citations ?? []).map((c) => [c.raw, c])), [citations]);
  const markdown = useMemo(() => linkCitations(content), [content]);

  return (
    <div className="answer">
      <div className="markdown">
        <ReactMarkdown
          remarkPlugins={[remarkGfm]}
          rehypePlugins={[[rehypeHighlight, { detect: false }]]}
          components={{
            a: ({ href, children }) => {
              if (href?.startsWith(CITE_PREFIX)) {
                const key = decodeURIComponent(href.slice(CITE_PREFIX.length));
                return <Chip citeKey={key} citation={byKey.get(key)} pending={citations === null} />;
              }
              return (
                <a href={href} target="_blank" rel="noreferrer">
                  {children}
                </a>
              );
            },
          }}
        >
          {markdown}
        </ReactMarkdown>
      </div>
      {citations && citations.length > 0 && <Sources citations={citations} />}
    </div>
  );
}

function Chip({ citeKey, citation, pending }: { citeKey: string; citation?: Citation; pending: boolean }) {
  const colon = citeKey.lastIndexOf(":");
  const path = citation?.path ?? citeKey.slice(0, colon);
  const range = citeKey.slice(colon + 1);
  const label = `${basename(path)}:${range}`;
  if (citation?.verified && citation.url) {
    return (
      <a className="chip verified" href={citation.url} target="_blank" rel="noreferrer" title={`${path} lines ${range}`}>
        {label}
      </a>
    );
  }
  if (pending) {
    return (
      <span className="chip pending" title="Checking citation…">
        {label}
      </span>
    );
  }
  return (
    <span className="chip unverified" title="Unverified: this range was not in the code retrieved for the answer">
      {label} <span aria-hidden="true">⚠</span>
    </span>
  );
}

function Sources({ citations }: { citations: Citation[] }) {
  const verified = citations.filter((c) => c.verified);
  const unverified = citations.filter((c) => !c.verified);
  return (
    <div className="sources">
      <div className="sources-title">Sources</div>
      <ol>
        {verified.map((c) => (
          <li key={c.raw}>
            <a href={c.url!} target="_blank" rel="noreferrer">
              {c.path}
            </a>{" "}
            <span className="muted">
              lines {c.startLine}–{c.endLine}
            </span>
          </li>
        ))}
        {unverified.map((c) => (
          <li key={c.raw} className="unverified-source">
            <span>{c.path}</span>{" "}
            <span className="muted">
              lines {c.startLine}–{c.endLine} · unverified
            </span>
          </li>
        ))}
      </ol>
    </div>
  );
}

export default memo(Answer);
