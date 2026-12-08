package dev.repopilot.github;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.repopilot.auth.CurrentUser;
import dev.repopilot.repo.Repo;
import dev.repopilot.repo.RepoRepository;
import dev.repopilot.repo.RepoStatus;

@RestController
public class GitHubController {

    public record IndexInfo(long id, RepoStatus status, String commitSha) {
    }

    public record GitHubRepoView(
            String owner, String name, String fullName, boolean isPrivate, String description,
            String language, String defaultBranch, Instant updatedAt, IndexInfo index) {
    }

    private final GitHubClient github;
    private final RepoRepository repos;

    public GitHubController(GitHubClient github, RepoRepository repos) {
        this.github = github;
        this.repos = repos;
    }

    /** The user's GitHub repos, each annotated with its RepoPilot index (or null). */
    @GetMapping("/api/github/repos")
    List<GitHubRepoView> list(@AuthenticationPrincipal OAuth2User principal,
                              @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client) {
        Map<String, Repo> indexed = repos.findAllByUser(CurrentUser.id(principal)).stream()
                .collect(Collectors.toMap(r -> r.fullName().toLowerCase(), Function.identity(), (a, b) -> a));
        return github.listRepos(client.getAccessToken().getTokenValue()).stream()
                .map(g -> {
                    Repo r = indexed.get((g.ownerLogin() + "/" + g.name()).toLowerCase());
                    return new GitHubRepoView(g.ownerLogin(), g.name(), g.fullName(), g.isPrivate(),
                            g.description(), g.language(), g.defaultBranch(), g.updatedAt(),
                            r == null ? null : new IndexInfo(r.id(), r.status(), r.commitSha()));
                })
                .toList();
    }
}
