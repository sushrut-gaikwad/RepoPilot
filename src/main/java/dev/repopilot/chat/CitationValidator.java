package dev.repopilot.chat;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import dev.repopilot.retrieval.RetrievedChunk;

/**
 * Checks each citation against the chunks that were actually in the prompt. A citation is verified
 * when its path names a retrieved file (exactly, or as an unambiguous path suffix like
 * {@code JwtFilter.java}) and its whole range lies inside one retrieved chunk of that file.
 */
public final class CitationValidator {

    /**
     * {@code raw} is the citation as written; {@code path} is resolved to the full repo path when
     * verified. {@code url} links to the range at the indexed commit, null when unverified.
     */
    public record CheckedCitation(String raw, String path, int startLine, int endLine, boolean verified, String url) {
    }

    private CitationValidator() {
    }

    public static List<CheckedCitation> validate(List<CitationParser.Citation> citations, List<RetrievedChunk> context,
                                                 String owner, String repo, String sha) {
        return citations.stream().map(c -> check(c, context, owner, repo, sha)).toList();
    }

    static CheckedCitation check(CitationParser.Citation c, List<RetrievedChunk> context, String owner, String repo,
                                 String sha) {
        String raw = c.path() + ":" + c.start() + "-" + c.end();
        String path = resolvePath(c.path(), context);
        boolean inRange = path != null && context.stream()
                .anyMatch(ch -> ch.path().equals(path) && ch.contains(c.start(), c.end()));
        if (!inRange) {
            return new CheckedCitation(raw, path == null ? c.path() : path, c.start(), c.end(), false, null);
        }
        return new CheckedCitation(raw, path, c.start(), c.end(), true, githubUrl(owner, repo, sha, path, c.start(), c.end()));
    }

    /** Exact path, else the single retrieved path ending in "/" + cited; null if none or ambiguous. */
    static String resolvePath(String cited, List<RetrievedChunk> context) {
        String normalized = cited.startsWith("./") ? cited.substring(2) : cited.startsWith("/") ? cited.substring(1) : cited;
        List<String> paths = context.stream().map(RetrievedChunk::path).distinct().toList();
        if (paths.contains(normalized)) {
            return normalized;
        }
        List<String> suffix = paths.stream().filter(p -> p.endsWith("/" + normalized)).toList();
        return suffix.size() == 1 ? suffix.getFirst() : null;
    }

    public static String githubUrl(String owner, String repo, String sha, String path, int start, int end) {
        String encodedPath = Arrays.stream(path.split("/"))
                .map(seg -> URLEncoder.encode(seg, StandardCharsets.UTF_8).replace("+", "%20"))
                .collect(Collectors.joining("/"));
        String anchor = start == end ? "#L" + start : "#L" + start + "-L" + end;
        return "https://github.com/" + owner + "/" + repo + "/blob/" + sha + "/" + encodedPath + anchor;
    }
}
