package dev.repopilot.indexing;

import java.util.Locale;
import java.util.Map;

/** Maps a file path to a short language id used for chunker choice, prompts and syntax highlighting. */
public final class Languages {

    private static final Map<String, String> BY_EXTENSION = Map.ofEntries(
            Map.entry("java", "java"), Map.entry("kt", "kotlin"), Map.entry("kts", "kotlin"),
            Map.entry("scala", "scala"), Map.entry("groovy", "groovy"), Map.entry("gradle", "groovy"),
            Map.entry("py", "python"), Map.entry("rb", "ruby"), Map.entry("php", "php"),
            Map.entry("js", "javascript"), Map.entry("jsx", "javascript"), Map.entry("mjs", "javascript"),
            Map.entry("cjs", "javascript"), Map.entry("ts", "typescript"), Map.entry("tsx", "typescript"),
            Map.entry("go", "go"), Map.entry("rs", "rust"), Map.entry("c", "c"), Map.entry("h", "c"),
            Map.entry("cpp", "cpp"), Map.entry("cc", "cpp"), Map.entry("hpp", "cpp"), Map.entry("cs", "csharp"),
            Map.entry("swift", "swift"), Map.entry("sh", "shell"), Map.entry("bash", "shell"),
            Map.entry("ps1", "powershell"), Map.entry("sql", "sql"), Map.entry("md", "markdown"),
            Map.entry("markdown", "markdown"), Map.entry("yml", "yaml"), Map.entry("yaml", "yaml"),
            Map.entry("json", "json"), Map.entry("xml", "xml"), Map.entry("html", "html"),
            Map.entry("css", "css"), Map.entry("scss", "css"), Map.entry("toml", "toml"),
            Map.entry("properties", "properties"), Map.entry("vue", "vue"), Map.entry("svelte", "svelte"));

    private Languages() {
    }

    public static String detect(String path) {
        String file = path.substring(path.lastIndexOf('/') + 1);
        String lower = file.toLowerCase(Locale.ROOT);
        if (lower.equals("dockerfile") || lower.startsWith("dockerfile.")) {
            return "dockerfile";
        }
        if (lower.equals("makefile")) {
            return "makefile";
        }
        int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return "text";
        }
        return BY_EXTENSION.getOrDefault(lower.substring(dot + 1), "text");
    }
}
