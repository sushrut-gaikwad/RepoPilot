package dev.repopilot.auth;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class UserRepository {

    private final JdbcClient jdbc;

    public UserRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Inserts or refreshes the user keyed by GitHub id; returns the app user id. */
    public long upsert(long githubId, String login, String avatarUrl) {
        return jdbc.sql("""
                        INSERT INTO app_user (github_id, login, avatar_url)
                        VALUES (:githubId, :login, :avatarUrl)
                        ON CONFLICT (github_id) DO UPDATE
                            SET login = EXCLUDED.login, avatar_url = EXCLUDED.avatar_url
                        RETURNING id
                        """)
                .param("githubId", githubId)
                .param("login", login)
                .param("avatarUrl", avatarUrl)
                .query(Long.class)
                .single();
    }
}
