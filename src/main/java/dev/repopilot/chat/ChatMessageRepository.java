package dev.repopilot.chat;

import java.time.Instant;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ChatMessageRepository {

    public record StoredMessage(long id, String role, String content, String citationsJson, Instant createdAt) {
    }

    private final JdbcClient jdbc;

    public ChatMessageRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long insert(long repositoryId, long userId, String role, String content, String citationsJson) {
        return jdbc.sql("""
                        INSERT INTO chat_message (repository_id, user_id, role, content, citations)
                        VALUES (:repo, :user, :role, :content, CAST(:citations AS jsonb)) RETURNING id""")
                .param("repo", repositoryId).param("user", userId).param("role", role)
                .param("content", content).param("citations", citationsJson)
                .query(Long.class).single();
    }

    /** Whole history of a repo's chat, oldest first. */
    public List<StoredMessage> findAll(long repositoryId) {
        return jdbc.sql("""
                        SELECT id, role, content, citations::text AS citations, created_at
                        FROM chat_message WHERE repository_id = :repo ORDER BY created_at, id""")
                .param("repo", repositoryId)
                .query((rs, n) -> new StoredMessage(rs.getLong("id"), rs.getString("role"), rs.getString("content"),
                        rs.getString("citations"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    /** The latest {@code limit} messages, oldest first. */
    public List<StoredMessage> recent(long repositoryId, int limit) {
        List<StoredMessage> newestFirst = jdbc.sql("""
                        SELECT id, role, content, citations::text AS citations, created_at
                        FROM chat_message WHERE repository_id = :repo ORDER BY created_at DESC, id DESC LIMIT :limit""")
                .param("repo", repositoryId).param("limit", limit)
                .query((rs, n) -> new StoredMessage(rs.getLong("id"), rs.getString("role"), rs.getString("content"),
                        rs.getString("citations"), rs.getTimestamp("created_at").toInstant()))
                .list();
        return newestFirst.reversed();
    }
}
