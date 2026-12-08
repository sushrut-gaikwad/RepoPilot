package dev.repopilot.indexing;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.util.FileSystemUtils;

import dev.repopilot.github.GitHubClient;
import dev.repopilot.github.GitHubRepo;
import dev.repopilot.llm.NvidiaApiException;
import dev.repopilot.llm.NvidiaEmbeddingClient;
import dev.repopilot.repo.Repo;
import dev.repopilot.repo.RepoRepository;
import dev.repopilot.repo.RepoStatus;
import dev.repopilot.retrieval.ChunkRepository;

/**
 * Indexing pipeline: resolve head SHA → download tarball → filter + chunk → embed as passages → store.
 * Runs on {@code indexingExecutor}; status and progress are written to {@code repository} as it goes.
 * The GitHub token lives only in the job's memory and is never persisted or logged.
 */
@Service
public class IndexingService {

    private static final Logger log = LoggerFactory.getLogger(IndexingService.class);
    private static final int PROGRESS_EVERY_FILES = 25;

    public record IndexRequest(Repo repo, boolean started) {
    }

    private final GitHubClient github;
    private final FileFilter fileFilter;
    private final Chunkers chunkers;
    private final NvidiaEmbeddingClient embeddings;
    private final RepoRepository repos;
    private final ChunkRepository chunkRepo;
    private final TaskExecutor executor;

    public IndexingService(GitHubClient github, FileFilter fileFilter, Chunkers chunkers,
                           NvidiaEmbeddingClient embeddings, RepoRepository repos, ChunkRepository chunkRepo,
                           @Qualifier("indexingExecutor") TaskExecutor executor) {
        this.github = github;
        this.fileFilter = fileFilter;
        this.chunkers = chunkers;
        this.embeddings = embeddings;
        this.repos = repos;
        this.chunkRepo = chunkRepo;
        this.executor = executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    void failInterruptedJobs() {
        int n = repos.failInterrupted();
        if (n > 0) {
            log.warn("Marked {} interrupted indexing job(s) as FAILED", n);
        }
    }

    /**
     * Starts indexing {@code owner/name} at its default branch head. Does nothing if a job is already
     * running, or if the index is READY at the same commit SHA.
     */
    public IndexRequest requestIndexing(long userId, String token, String owner, String name) {
        GitHubRepo gh = github.getRepo(token, owner, name);
        String canonicalOwner = gh.ownerLogin();
        String canonicalName = gh.name();
        String sha = github.headSha(token, canonicalOwner, canonicalName, gh.defaultBranch());

        Optional<Repo> existing = repos.findByUserAndName(userId, canonicalOwner, canonicalName);
        if (existing.isPresent()) {
            Repo r = existing.get();
            if (r.status().inProgress()) {
                return new IndexRequest(r, false);
            }
            if (r.status() == RepoStatus.READY && sha.equals(r.commitSha())) {
                log.info("Skipping re-index of {}: already READY at {}", r.fullName(), shortSha(sha));
                return new IndexRequest(r, false);
            }
        }

        Repo queued = repos.queue(userId, canonicalOwner, canonicalName, gh.defaultBranch(), sha);
        try {
            executor.execute(() -> run(queued.id(), token, canonicalOwner, canonicalName, sha));
        } catch (TaskRejectedException e) {
            repos.markFailed(queued.id(), "Indexing queue is full; try again later");
            return new IndexRequest(repos.findById(queued.id()).orElse(queued), false);
        }
        log.info("Queued indexing of {}@{} (repo id {})", queued.fullName(), shortSha(sha), queued.id());
        return new IndexRequest(queued, true);
    }

    void run(long repoId, String token, String owner, String name, String sha) {
        Path tmp = null;
        long jobStart = System.nanoTime();
        try {
            // DOWNLOADING
            repos.updateStatus(repoId, RepoStatus.DOWNLOADING);
            long t = System.nanoTime();
            tmp = Files.createTempDirectory("repopilot-" + repoId + "-");
            github.downloadAndExtract(token, owner, name, sha, tmp);
            log.info("[repo {}] stage=download took {} ms", repoId, ms(t));

            // CHUNKING
            ensureNotDeleted(repoId);
            repos.updateStatus(repoId, RepoStatus.CHUNKING);
            t = System.nanoTime();
            List<Chunk> chunks = chunkFiles(repoId, tmp);
            log.info("[repo {}] stage=chunk took {} ms, {} chunks", repoId, ms(t), chunks.size());
            if (chunks.isEmpty()) {
                throw new IllegalStateException("No indexable files found");
            }

            // EMBEDDING
            ensureNotDeleted(repoId);
            repos.updateStatus(repoId, RepoStatus.EMBEDDING);
            repos.updateChunks(repoId, chunks.size(), 0);
            chunkRepo.deleteByRepository(repoId); // drop the previous index, if any
            t = System.nanoTime();
            int skipped = embedAndStore(repoId, chunks);
            log.info("[repo {}] stage=embed took {} ms, {} chunk(s) rejected by the embedding API", repoId, ms(t), skipped);
            if (skipped == chunks.size()) {
                throw new IllegalStateException("The embedding API rejected every chunk");
            }

            repos.markReady(repoId);
            log.info("[repo {}] READY: {}/{}@{} in {} ms", repoId, owner, name, shortSha(sha), ms(jobStart));
        } catch (RepoDeletedException e) {
            log.info("[repo {}] deleted during indexing; stopping", repoId);
        } catch (Exception e) {
            log.error("[repo {}] indexing failed: {}", repoId, e.toString());
            repos.markFailed(repoId, safeMessage(e));
        } finally {
            if (tmp != null) {
                try {
                    FileSystemUtils.deleteRecursively(tmp);
                } catch (IOException e) {
                    log.warn("Could not delete temp dir {}", tmp);
                }
            }
        }
    }

    private List<Chunk> chunkFiles(long repoId, Path root) {
        List<Path> files = fileFilter.candidateFiles(root);
        repos.updateFiles(repoId, files.size(), 0);
        List<Chunk> chunks = new ArrayList<>();
        for (int i = 0; i < files.size(); i++) {
            Path file = files.get(i);
            String rel = FileFilter.relative(root, file);
            try {
                fileFilter.readText(file).ifPresent(text -> chunks.addAll(chunkers.chunk(rel, text)));
            } catch (RuntimeException e) {
                log.warn("[repo {}] skipping {}: {}", repoId, rel, e.toString());
            }
            if ((i + 1) % PROGRESS_EVERY_FILES == 0) {
                repos.updateFiles(repoId, files.size(), i + 1);
            }
        }
        repos.updateFiles(repoId, files.size(), files.size());
        return chunks;
    }

    /** Embeds and stores all chunks in batches; returns how many chunks the API rejected and were skipped. */
    private int embedAndStore(long repoId, List<Chunk> chunks) {
        int batch = embeddings.batchSize();
        int skipped = 0;
        for (int i = 0; i < chunks.size(); i += batch) {
            ensureNotDeleted(repoId);
            List<Chunk> slice = chunks.subList(i, Math.min(i + batch, chunks.size()));
            skipped += embedAndStoreBatch(repoId, slice);
            repos.updateChunks(repoId, chunks.size(), i + slice.size());
        }
        return skipped;
    }

    /**
     * NVIDIA screens embedding inputs and rejects a whole batch (HTTP 422) if one input is flagged.
     * Split the batch and retry the halves so only the flagged chunks are skipped, not the repository.
     */
    private int embedAndStoreBatch(long repoId, List<Chunk> slice) {
        try {
            List<float[]> vectors = embeddings.embedPassages(slice.stream().map(Chunk::embeddingText).toList());
            chunkRepo.insertBatch(repoId, slice, vectors);
            return 0;
        } catch (NvidiaApiException e) {
            if (e.status() != 422) {
                throw e;
            }
            if (slice.size() == 1) {
                Chunk c = slice.getFirst();
                log.warn("[repo {}] skipping {}:{}-{}: {}", repoId, c.path(), c.startLine(), c.endLine(), e.getMessage());
                return 1;
            }
            int mid = slice.size() / 2;
            return embedAndStoreBatch(repoId, slice.subList(0, mid)) + embedAndStoreBatch(repoId, slice.subList(mid, slice.size()));
        }
    }

    private void ensureNotDeleted(long repoId) {
        if (repos.findById(repoId).isEmpty()) {
            throw new RepoDeletedException();
        }
    }

    private static final class RepoDeletedException extends RuntimeException {
    }

    static String safeMessage(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.length() > 500 ? m.substring(0, 500) : m;
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }

    private static long ms(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
