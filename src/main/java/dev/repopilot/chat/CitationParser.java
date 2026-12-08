package dev.repopilot.chat;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Extracts {@code [path:start-end]} citations from an answer. Also accepts {@code [path:42]},
 * {@code [path:L42-L45]}, backticked paths, and several citations in one bracket separated by
 * commas or semicolons. A path must contain a dot or slash, so Python slices like {@code [1:3]} are
 * ignored.
 */
public final class CitationParser {

    public record Citation(String path, int start, int end) {
    }

    private static final Pattern BRACKET = Pattern.compile("\\[([^\\[\\]\\n]{3,500})\\]");
    private static final Pattern ITEM = Pattern.compile(
            "^`?([^\\s`:\\[\\]]*[./][^\\s`:\\[\\]]*)`?\\s*:\\s*L?(\\d{1,7})(?:\\s*[-–]\\s*L?(\\d{1,7}))?$");

    private CitationParser() {
    }

    /** Distinct citations in order of first appearance. */
    public static List<Citation> parse(String answer) {
        Set<Citation> out = new LinkedHashSet<>();
        Matcher brackets = BRACKET.matcher(answer);
        while (brackets.find()) {
            for (String part : brackets.group(1).split("[,;]")) {
                Matcher m = ITEM.matcher(part.strip());
                if (!m.matches()) {
                    continue;
                }
                int start = Integer.parseInt(m.group(2));
                int end = m.group(3) == null ? start : Integer.parseInt(m.group(3));
                out.add(new Citation(m.group(1), start, end));
            }
        }
        return new ArrayList<>(out);
    }
}
