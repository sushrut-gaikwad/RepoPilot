// Turns [path:start-end] citations in an answer into Markdown links the chip renderer recognises.
// Mirrors the server's CitationParser closely enough that keys match CheckedCitation.raw.

export interface CitationRef {
  path: string;
  start: number;
  end: number;
}

export const CITE_PREFIX = "#cite:";

const BRACKET = /\[([^[\]\n]{3,500})\](?!\()/g;
const ITEM = /^`?([^\s`:[\]]*[./][^\s`:[\]]*)`?\s*:\s*L?(\d{1,7})(?:\s*[-–]\s*L?(\d{1,7}))?$/;

export function citationKey(c: CitationRef): string {
  return `${c.path}:${c.start}-${c.end}`;
}

function parseBracket(inner: string): CitationRef[] | null {
  const refs: CitationRef[] = [];
  for (const part of inner.split(/[,;]/)) {
    const m = ITEM.exec(part.trim());
    if (!m) return null;
    const start = Number(m[2]);
    refs.push({ path: m[1], start, end: m[3] ? Number(m[3]) : start });
  }
  return refs;
}

/** Replaces citations outside fenced code blocks with links like [JwtFilter.java:42-67](#cite:...). */
export function linkCitations(markdown: string): string {
  let inFence = false;
  return markdown
    .split("\n")
    .map((line) => {
      if (/^\s{0,3}(```|~~~)/.test(line)) {
        inFence = !inFence;
        return line;
      }
      if (inFence) return line;
      return line.replace(BRACKET, (whole, inner: string) => {
        const refs = parseBracket(inner);
        if (!refs) return whole;
        return refs
          .map((r) => `[${r.path}:${r.start}-${r.end}](${CITE_PREFIX}${encodeURIComponent(citationKey(r))})`)
          .join(" ");
      });
    })
    .join("\n");
}

export function basename(path: string): string {
  return path.slice(path.lastIndexOf("/") + 1);
}
