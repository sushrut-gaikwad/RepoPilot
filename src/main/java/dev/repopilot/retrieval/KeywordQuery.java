package dev.repopilot.retrieval;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Turns a natural-language question into a {@code websearch_to_tsquery} string that ORs the useful
 * terms. ANDing every word of "how does the filter validate tokens" would match almost nothing.
 */
public final class KeywordQuery {

    private static final Pattern WORD = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*|\\d{2,}");
    private static final int MAX_TERMS = 12;

    static final Set<String> STOPWORDS = Set.of(
            "a", "an", "and", "are", "as", "at", "be", "by", "can", "do", "does", "did", "for", "from", "how",
            "i", "if", "in", "into", "is", "it", "its", "me", "my", "of", "on", "or", "our", "show", "so",
            "that", "the", "their", "there", "these", "this", "to", "was", "we", "what", "when", "where",
            "which", "who", "why", "will", "with", "you", "your", "code", "file", "files", "function",
            "method", "class", "repo", "repository", "work", "works", "used", "use", "get", "happens",
            "explain", "tell", "about", "any", "all", "not", "no", "have", "has");

    private KeywordQuery() {
    }

    /** E.g. "How does JwtFilter validate tokens?" → "jwtfilter or validate or tokens"; empty if no terms. */
    public static String from(String question) {
        Set<String> terms = new LinkedHashSet<>();
        Matcher m = WORD.matcher(question);
        while (m.find() && terms.size() < MAX_TERMS) {
            String w = m.group().toLowerCase(Locale.ROOT);
            if (w.length() >= 2 && !STOPWORDS.contains(w)) {
                terms.add(w);
            }
        }
        return String.join(" or ", terms);
    }
}
