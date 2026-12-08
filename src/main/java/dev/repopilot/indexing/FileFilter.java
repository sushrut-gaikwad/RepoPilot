package dev.repopilot.indexing;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

import org.springframework.stereotype.Component;

import dev.repopilot.config.IndexingProperties;

/** Decides which files of an extracted repository are worth indexing. */
@Component
public class FileFilter {

    static final Set<String> EXCLUDED_DIRS = Set.of(
            ".git", "node_modules", "target", "build", "dist", "vendor", ".idea", ".vscode", ".gradle",
            ".mvn", "out", "__pycache__", ".venv", "venv", ".next", ".nuxt", "coverage", ".pytest_cache",
            ".tox", "bower_components", ".terraform");

    static final Set<String> LOCK_FILES = Set.of(
            "package-lock.json", "yarn.lock", "pnpm-lock.yaml", "npm-shrinkwrap.json", "cargo.lock",
            "poetry.lock", "pipfile.lock", "gemfile.lock", "composer.lock", "go.sum", "mix.lock", "uv.lock");

    static final Set<String> BINARY_EXTENSIONS = Set.of(
            "png", "jpg", "jpeg", "gif", "bmp", "ico", "svg", "webp", "tif", "tiff", "psd",
            "pdf", "zip", "gz", "tgz", "tar", "7z", "rar", "jar", "war", "ear", "class", "exe", "dll", "so",
            "dylib", "bin", "o", "a", "lib", "pyc", "woff", "woff2", "ttf", "eot", "otf", "mp3", "mp4",
            "mov", "avi", "wav", "flac", "ogg", "webm", "db", "sqlite", "parquet", "pkl", "onnx", "pt", "lock");

    private static final int SNIFF_BYTES = 8000;
    private static final int MAX_LINE_CHARS = 1000;

    private final IndexingProperties props;

    public FileFilter(IndexingProperties props) {
        this.props = props;
    }

    /** Candidate files under {@code root} (path, size and name rules), sorted by path, capped at maxFiles. */
    public List<Path> candidateFiles(Path root) {
        try (Stream<Path> walk = Files.walk(root)) {
            return walk
                    .filter(Files::isRegularFile)
                    .filter(p -> !isExcludedPath(relative(root, p)))
                    .filter(p -> size(p) <= props.maxFileBytes())
                    .sorted(Comparator.comparing(p -> relative(root, p)))
                    .limit(props.maxFiles())
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Path-only rules: excluded directories, lock files, binaries/images, minified or generated names. */
    public boolean isExcludedPath(String relativePath) {
        String[] parts = relativePath.split("/");
        for (int i = 0; i < parts.length - 1; i++) {
            if (EXCLUDED_DIRS.contains(parts[i])) {
                return true;
            }
        }
        String name = parts[parts.length - 1].toLowerCase(Locale.ROOT);
        if (LOCK_FILES.contains(name)) {
            return true;
        }
        int dot = name.lastIndexOf('.');
        String ext = dot < 0 ? "" : name.substring(dot + 1);
        if (BINARY_EXTENSIONS.contains(ext)) {
            return true;
        }
        return name.contains(".min.") || name.endsWith(".map") || name.contains(".bundle.")
                || name.contains(".generated.") || name.endsWith("_pb2.py") || name.endsWith(".pb.go")
                || name.endsWith(".designer.cs") || name.equals(".ds_store");
    }

    /**
     * Reads the file as UTF-8 text. Empty if it looks binary (NUL bytes) or minified (very long lines).
     */
    public Optional<String> readText(Path file) {
        byte[] bytes;
        try {
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            return Optional.empty();
        }
        int sniff = Math.min(bytes.length, SNIFF_BYTES);
        for (int i = 0; i < sniff; i++) {
            if (bytes[i] == 0) {
                return Optional.empty();
            }
        }
        String text = decode(bytes);
        if (text.isBlank() || hasVeryLongLine(text)) {
            return Optional.empty();
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        return Optional.of(text);
    }

    public static String relative(Path root, Path file) {
        return root.relativize(file).toString().replace('\\', '/');
    }

    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return new String(bytes, StandardCharsets.ISO_8859_1);
        }
    }

    private static boolean hasVeryLongLine(String text) {
        int lineLen = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n' || c == '\r') {
                lineLen = 0;
            } else if (++lineLen > MAX_LINE_CHARS) {
                return true;
            }
        }
        return false;
    }

    private static long size(Path p) {
        try {
            return Files.size(p);
        } catch (IOException e) {
            return Long.MAX_VALUE;
        }
    }
}
