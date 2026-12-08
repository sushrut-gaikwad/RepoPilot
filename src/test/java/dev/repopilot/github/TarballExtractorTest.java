package dev.repopilot.github;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TarballExtractorTest {

    @TempDir
    Path tmp;

    @Test
    void stripsTopLevelFolderAndWritesFiles() throws IOException {
        byte[] tgz = new TarballFixtures()
                .dir("acme-demo-abc1234/")
                .dir("acme-demo-abc1234/src/")
                .file("acme-demo-abc1234/src/App.java", "class App {}\n")
                .file("acme-demo-abc1234/README.md", "# Demo\n")
                .build();

        var result = new TarballExtractor(1_000, 10_000).extract(new ByteArrayInputStream(tgz), tmp.resolve("out"));

        assertThat(result.filesWritten()).isEqualTo(2);
        assertThat(result.entriesSkipped()).isZero();
        assertThat(Files.readString(tmp.resolve("out/src/App.java"))).isEqualTo("class App {}\n");
        assertThat(Files.readString(tmp.resolve("out/README.md"))).isEqualTo("# Demo\n");
        assertThat(tmp.resolve("out/acme-demo-abc1234")).doesNotExist();
    }

    @Test
    void skipsPathTraversalSymlinksAndOversizedFiles() throws IOException {
        byte[] tgz = new TarballFixtures()
                .file("acme-demo-abc/../../escape.txt", "pwned")
                .file("acme-demo-abc/ok.txt", "fine")
                .symlink("acme-demo-abc/link", "/etc/passwd")
                .file("acme-demo-abc/huge.bin", new byte[2_000])
                .build();

        Path out = tmp.resolve("out");
        var result = new TarballExtractor(1_000, 10_000).extract(new ByteArrayInputStream(tgz), out);

        assertThat(result.filesWritten()).isEqualTo(1);
        assertThat(result.entriesSkipped()).isEqualTo(3);
        assertThat(out.resolve("ok.txt")).hasContent("fine");
        assertThat(tmp.resolve("escape.txt")).doesNotExist();
        assertThat(out.getParent().resolve("escape.txt")).doesNotExist();
        assertThat(out.resolve("link")).doesNotExist();
        assertThat(out.resolve("huge.bin")).doesNotExist();
    }

    @Test
    void failsWhenTotalSizeExceedsLimit() throws IOException {
        byte[] tgz = new TarballFixtures()
                .file("r/a.txt", new byte[600])
                .file("r/b.txt", new byte[600])
                .build();

        assertThatThrownBy(() -> new TarballExtractor(1_000, 1_000).extract(new ByteArrayInputStream(tgz), tmp))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("extraction limit");
    }

    @Test
    void stripTopLevel() {
        assertThat(TarballExtractor.stripTopLevel("o-r-sha/src/A.java")).isEqualTo("src/A.java");
        assertThat(TarballExtractor.stripTopLevel("./o-r-sha/A.java")).isEqualTo("A.java");
        assertThat(TarballExtractor.stripTopLevel("pax_global_header")).isEmpty();
    }
}
