package dev.repopilot.repo;

import java.time.Instant;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.annotation.RegisteredOAuth2AuthorizedClient;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.repopilot.auth.CurrentUser;
import dev.repopilot.common.NotFoundException;
import dev.repopilot.indexing.IndexingService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

@RestController
@RequestMapping("/api/repos")
public class RepoController {

    public record IndexRepoRequest(
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{1,100}") String owner,
            @NotBlank @Pattern(regexp = "[A-Za-z0-9_.-]{1,100}") String name) {
    }

    public record RepoView(
            long id, String owner, String name, String fullName, String defaultBranch, String commitSha,
            RepoStatus status, int progress, int filesTotal, int filesProcessed, int chunksTotal,
            int chunksEmbedded, String error, Instant indexedAt) {

        static RepoView of(Repo r) {
            return new RepoView(r.id(), r.owner(), r.name(), r.fullName(), r.defaultBranch(), r.commitSha(),
                    r.status(), r.progress(), r.filesTotal(), r.filesProcessed(), r.chunksTotal(),
                    r.chunksEmbedded(), r.error(), r.indexedAt());
        }
    }

    private final RepoRepository repos;
    private final IndexingService indexing;

    public RepoController(RepoRepository repos, IndexingService indexing) {
        this.repos = repos;
        this.indexing = indexing;
    }

    /** Starts indexing: 202 when a job was started, 200 when already indexed at head or in progress. */
    @PostMapping
    ResponseEntity<RepoView> index(@AuthenticationPrincipal OAuth2User principal,
                                   @RegisteredOAuth2AuthorizedClient("github") OAuth2AuthorizedClient client,
                                   @Valid @RequestBody IndexRepoRequest req) {
        var result = indexing.requestIndexing(CurrentUser.id(principal),
                client.getAccessToken().getTokenValue(), req.owner(), req.name());
        return ResponseEntity.status(result.started() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(RepoView.of(result.repo()));
    }

    @GetMapping
    List<RepoView> list(@AuthenticationPrincipal OAuth2User principal) {
        return repos.findAllByUser(CurrentUser.id(principal)).stream().map(RepoView::of).toList();
    }

    @GetMapping("/{id}")
    RepoView get(@AuthenticationPrincipal OAuth2User principal, @PathVariable long id) {
        return RepoView.of(repos.findByIdAndUser(id, CurrentUser.id(principal))
                .orElseThrow(() -> new NotFoundException("Repository " + id + " not found")));
    }

    /** Deletes the index (chunks and chat history cascade). */
    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@AuthenticationPrincipal OAuth2User principal, @PathVariable long id) {
        if (!repos.delete(id, CurrentUser.id(principal))) {
            throw new NotFoundException("Repository " + id + " not found");
        }
        return ResponseEntity.noContent().build();
    }
}
