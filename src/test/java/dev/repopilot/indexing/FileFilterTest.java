package dev.repopilot.indexing;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import dev.repopilot.config.IndexingProperties;

class FileFilterTest {

    @TempDir
    Path root;

    private final FileFilter filter = new FileFilter(new IndexingProperties(1_000, 3, 60, 10, 150));

    @Test
    void excludesDirectoriesLockFilesBinariesAndMinified() {
        assertThat(filter.isExcludedPath("src/main/App.java")).isFalse();
        assertThat(filter.isExcludedPath("README.md")).isFalse();
        assertThat(filter.isExcludedPath("Dockerfile")).isFalse();

        assertThat(filter.isExcludedPath(".git/config")).isTrue();
        assertThat(filter.isExcludedPath("web/node_modules/react/index.js")).isTrue();
        assertThat(filter.isExcludedPath("target/classes/App.class")).isTrue();
        assertThat(filter.isExcludedPath("build/out.txt")).isTrue();
        assertThat(filter.isExcludedPath("dist/app.js")).isTrue();
        assertThat(filter.isExcludedPath("vendor/lib.go")).isTrue();
        assertThat(filter.isExcludedPath(".idea/workspace.xml")).isTrue();
        assertThat(filter.isExcludedPath("package-lock.json")).isTrue();
        assertThat(filter.isExcludedPath("web/yarn.lock")).isTrue();
        assertThat(filter.isExcludedPath("Cargo.lock")).isTrue();
        assertThat(filter.isExcludedPath("docs/logo.PNG")).isTrue();
        assertThat(filter.isExcludedPath("static/app.min.js")).isTrue();
        assertThat(filter.isExcludedPath("static/app.js.map")).isTrue();
        assertThat(filter.isExcludedPath("api/user_pb2.py")).isTrue();
        assertThat(filter.isExcludedPath("lib/tool.jar")).isTrue();
    }

    @Test
    void candidateFilesAppliesRulesSizeAndCap() throws IOException {
        write("b/B.java", "class B {}");
        write("a/A.java", "class A {}");
        write("c/C.py", "x = 1");
        write("d/D.md", "# D");
        write("node_modules/x.js", "x");
        write("big.txt", "x".repeat(1_001));

        var files = filter.candidateFiles(root).stream().map(p -> FileFilter.relative(root, p)).toList();

        // sorted by path, big file and node_modules dropped, capped at 3
        assertThat(files).containsExactly("a/A.java", "b/B.java", "c/C.py");
    }

    @Test
    void readTextRejectsBinaryAndMinifiedContent() throws IOException {
        Path text = write("ok.txt", "﻿hello\nworld\n");
        Path binary = root.resolve("blob.dat");
        Files.write(binary, new byte[] {'P', 'K', 0, 1, 2});
        Path minified = write("one-line.js", "var a=1;".repeat(200));
        Path blank = write("blank.txt", "\n\n");

        assertThat(filter.readText(text)).contains("hello\nworld\n"); // BOM stripped
        assertThat(filter.readText(binary)).isEmpty();
        assertThat(filter.readText(minified)).isEmpty();
        assertThat(filter.readText(blank)).isEmpty();
    }

    @Test
    void languages() {
        assertThat(Languages.detect("src/A.java")).isEqualTo("java");
        assertThat(Languages.detect("x/y.py")).isEqualTo("python");
        assertThat(Languages.detect("README.md")).isEqualTo("markdown");
        assertThat(Languages.detect("web/App.tsx")).isEqualTo("typescript");
        assertThat(Languages.detect("Dockerfile")).isEqualTo("dockerfile");
        assertThat(Languages.detect("LICENSE")).isEqualTo("text");
    }

    private Path write(String rel, String content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
        return p;
    }
}
