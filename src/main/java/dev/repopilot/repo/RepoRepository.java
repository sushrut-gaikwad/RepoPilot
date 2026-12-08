package dev.repopilot.repo;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class RepoRepository {

    private final JdbcClient jdbc;

    public RepoRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<Repo> findAllByUser(long userId) {
        return jdbc.sql("SELECT * FROM repository WHERE user_id = :userId ORDER BY id DESC")
                .param("userId", userId)
                .query(RepoRepository::map)
                .list();
    }

    /** Scoped by user: another user's repo is indistinguishable from a missing one. */
    public Optional<Repo> findByIdAndUser(long id, long userId) {
        return jdbc.sql("SELECT * FROM repository WHERE id = :id AND user_id = :userId")
                .param("id", id)
                .param("userId", userId)
                .query(RepoRepository::map)
                .optional();
    }

    public Optional<Repo> findById(long id) {
        return jdbc.sql("SELECT * FROM repository WHERE id = :id").param("id", id)
                .query(RepoRepository::map).optional();
    }

    public Optional<Repo> findByUserAndName(long userId, String owner, String name) {
        return jdbc.sql("""
                        SELECT * FROM repository
                        WHERE user_id = :userId AND lower(owner) = lower(:owner) AND lower(name) = lower(:name)""")
                .param("userId", userId).param("owner", owner).param("name", name)
                .query(RepoRepository::map)
                .optional();
    }

    /** Creates the row, or resets an existing one to QUEUED for a fresh index of {@code sha}. */
    public Repo queue(long userId, String owner, String name, String defaultBranch, String sha) {
        return jdbc.sql("""
                        INSERT INTO repository (user_id, owner, name, default_branch, commit_sha, status)
                        VALUES (:userId, :owner, :name, :branch, :sha, 'QUEUED')
                        ON CONFLICT (user_id, owner, name) DO UPDATE SET
                            default_branch = EXCLUDED.default_branch, commit_sha = EXCLUDED.commit_sha,
                            status = 'QUEUED', files_total = 0, files_processed = 0, chunks_total = 0,
                            chunks_embedded = 0, error = NULL
                        RETURNING *""")
                .param("userId", userId).param("owner", owner).param("name", name)
                .param("branch", defaultBranch).param("sha", sha)
                .query(RepoRepository::map)
                .single();
    }

    public void updateStatus(long id, RepoStatus status) {
        jdbc.sql("UPDATE repository SET status = :s WHERE id = :id")
                .param("s", status.name()).param("id", id).update();
    }

    public void updateFiles(long id, int total, int processed) {
        jdbc.sql("UPDATE repository SET files_total = :t, files_processed = :p WHERE id = :id")
                .param("t", total).param("p", processed).param("id", id).update();
    }

    public void updateChunks(long id, int total, int embedded) {
        jdbc.sql("UPDATE repository SET chunks_total = :t, chunks_embedded = :e WHERE id = :id")
                .param("t", total).param("e", embedded).param("id", id).update();
    }

    public void markReady(long id) {
        jdbc.sql("UPDATE repository SET status = 'READY', error = NULL, indexed_at = now() WHERE id = :id")
                .param("id", id).update();
    }

    public void markFailed(long id, String error) {
        jdbc.sql("UPDATE repository SET status = 'FAILED', error = :e WHERE id = :id")
                .param("e", error).param("id", id).update();
    }

    /** Jobs don't survive a restart; mark anything left in progress as failed. */
    public int failInterrupted() {
        return jdbc.sql("""
                        UPDATE repository SET status = 'FAILED', error = 'Indexing was interrupted by a restart'
                        WHERE status IN ('QUEUED', 'DOWNLOADING', 'CHUNKING', 'EMBEDDING')""")
                .update();
    }

    public boolean delete(long id, long userId) {
        return jdbc.sql("DELETE FROM repository WHERE id = :id AND user_id = :userId")
                .param("id", id).param("userId", userId).update() > 0;
    }

    static Repo map(ResultSet rs, int row) throws SQLException {
        Timestamp indexedAt = rs.getTimestamp("indexed_at");
        return new Repo(
                rs.getLong("id"),
                rs.getLong("user_id"),
                rs.getString("owner"),
                rs.getString("name"),
                rs.getString("default_branch"),
                rs.getString("commit_sha"),
                RepoStatus.valueOf(rs.getString("status")),
                rs.getInt("files_total"),
                rs.getInt("files_processed"),
                rs.getInt("chunks_total"),
                rs.getInt("chunks_embedded"),
                rs.getString("error"),
                indexedAt == null ? null : indexedAt.toInstant());
    }
}
