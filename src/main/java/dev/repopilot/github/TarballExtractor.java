package dev.repopilot.github;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream;

/**
 * Extracts a GitHub tarball ({@code owner-repo-sha/...}) into a directory, stripping the top-level
 * folder. Only regular files are written; links, devices and entries escaping the target are skipped.
 * Files larger than {@code maxFileBytes} are skipped (they would be filtered out later anyway).
 */
public class TarballExtractor {

    public record Result(Path root, int filesWritten, int entriesSkipped, long bytesWritten) {
    }

    private final long maxFileBytes;
    private final long maxTotalBytes;

    public TarballExtractor(long maxFileBytes, long maxTotalBytes) {
        this.maxFileBytes = maxFileBytes;
        this.maxTotalBytes = maxTotalBytes;
    }

    public Result extract(InputStream gzipTar, Path targetDir) throws IOException {
        Path root = targetDir.toAbsolutePath().normalize();
        Files.createDirectories(root);
        int written = 0;
        int skipped = 0;
        long total = 0;

        try (var tar = new TarArchiveInputStream(new GzipCompressorInputStream(new BufferedInputStream(gzipTar)))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    continue;
                }
                if (!isRegularFile(entry)) {
                    skipped++; // symlinks, hard links, devices
                    continue;
                }
                String relative = stripTopLevel(entry.getName());
                if (relative.isEmpty()) {
                    skipped++;
                    continue;
                }
                Path dest = root.resolve(relative).normalize();
                if (!dest.startsWith(root) || dest.equals(root)) {
                    skipped++; // path traversal ("zip slip")
                    continue;
                }
                if (entry.getSize() > maxFileBytes) {
                    skipped++;
                    continue;
                }
                if (total + entry.getSize() > maxTotalBytes) {
                    throw new IOException("Repository exceeds extraction limit of " + maxTotalBytes + " bytes");
                }
                Files.createDirectories(dest.getParent());
                try (OutputStream out = Files.newOutputStream(dest)) {
                    total += tar.transferTo(out);
                }
                written++;
            }
        }
        return new Result(root, written, skipped, total);
    }

    /** {@link TarArchiveEntry#isFile()} alone is true for symlinks, so check the link types explicitly. */
    private static boolean isRegularFile(TarArchiveEntry e) {
        return e.isFile() && !e.isSymbolicLink() && !e.isLink()
                && !e.isCharacterDevice() && !e.isBlockDevice() && !e.isFIFO();
    }

    /** {@code owner-repo-sha/src/A.java} → {@code src/A.java}. */
    static String stripTopLevel(String name) {
        String n = name.replace('\\', '/');
        while (n.startsWith("./")) {
            n = n.substring(2);
        }
        int slash = n.indexOf('/');
        return slash < 0 ? "" : n.substring(slash + 1);
    }
}
