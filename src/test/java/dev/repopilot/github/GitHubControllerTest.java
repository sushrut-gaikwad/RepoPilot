package dev.repopilot.github;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import dev.repopilot.IntegrationTest;
import dev.repopilot.TestUsers;
import dev.repopilot.auth.UserRepository;

@IntegrationTest
class GitHubControllerTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcClient jdbc;
    @Autowired ClientRegistrationRepository registrations;
    @MockitoBean GitHubClient github;

    @Test
    void listsGitHubReposWithIndexStatus() throws Exception {
        long userId = users.upsert(2001, "alice", null);
        long otherId = users.upsert(2002, "bob", null);
        long repoId = insertRepo(userId, "Acme", "demo", "READY", "abc123");
        insertRepo(otherId, "acme", "tools", "READY", "zzz"); // bob's index must not leak into alice's list

        when(github.listRepos(anyString())).thenReturn(List.of(
                repo("acme", "demo", true),
                repo("acme", "tools", false)));

        mvc.perform(get("/api/github/repos").with(TestUsers.login(registrations, userId, 2001, "alice")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].fullName").value("acme/demo"))
                .andExpect(jsonPath("$[0].isPrivate").value(true))
                .andExpect(jsonPath("$[0].index.id").value(repoId))
                .andExpect(jsonPath("$[0].index.status").value("READY"))
                .andExpect(jsonPath("$[0].index.commitSha").value("abc123"))
                .andExpect(jsonPath("$[1].fullName").value("acme/tools"))
                .andExpect(jsonPath("$[1].index").isEmpty());

        // token comes from the authorized client created by oauth2Login() in the test
        verify(github).listRepos("access-token");
    }

    @Test
    void revokedGitHubTokenMapsTo401Problem() throws Exception {
        long userId = users.upsert(2003, "carol", null);
        when(github.listRepos(anyString())).thenThrow(new GitHubException(401, "GitHub rejected the access token"));

        mvc.perform(get("/api/github/repos").with(TestUsers.login(registrations, userId, 2003, "carol")))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.title").value("GitHub API error"))
                .andExpect(jsonPath("$.status").value(401));
    }

    private long insertRepo(long userId, String owner, String name, String status, String sha) {
        return jdbc.sql("""
                        INSERT INTO repository (user_id, owner, name, status, commit_sha)
                        VALUES (?, ?, ?, ?, ?) RETURNING id""")
                .params(userId, owner, name, status, sha)
                .query(Long.class).single();
    }

    private static GitHubRepo repo(String owner, String name, boolean isPrivate) {
        return new GitHubRepo(name.hashCode(), name, owner + "/" + name, new GitHubRepo.Owner(owner), isPrivate,
                null, "Java", "main", Instant.parse("2026-12-01T00:00:00Z"));
    }
}
