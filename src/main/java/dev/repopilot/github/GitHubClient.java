package dev.repopilot.github;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import dev.repopilot.config.GitHubProperties;
import dev.repopilot.config.IndexingProperties;

/** Thin GitHub REST client. The token is passed per call and never logged. */
@Component
public class GitHubClient {

    private static final Logger log = LoggerFactory.getLogger(GitHubClient.class);
    private static final int PAGE_SIZE = 100;

    private final RestClient rest;
    private final GitHubProperties props;
    private final TarballExtractor extractor;

    public GitHubClient(RestClient.Builder builder, GitHubProperties props, IndexingProperties indexing) {
        this.props = props;
        HttpClient http = HttpClient.newBuilder()
                .connectTimeout(props.connectTimeout())
                .followRedirects(HttpClient.Redirect.NORMAL) // tarball endpoint redirects to codeload
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(props.readTimeout());
        this.rest = builder
                .baseUrl(props.apiBaseUrl())
                .requestFactory(factory)
                .defaultHeader(HttpHeaders.ACCEPT, "application/vnd.github+json")
                .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
                .defaultStatusHandler(HttpStatusCode::isError, (req, res) -> {
                    throw toException(res);
                })
                .build();
        this.extractor = new TarballExtractor(indexing.maxFileBytes(), props.maxExtractedBytes());
    }

    /** Repos the user can access (owned, collaborator, org member), most recently updated first. */
    public List<GitHubRepo> listRepos(String token) {
        List<GitHubRepo> all = new ArrayList<>();
        for (int page = 1; page <= props.maxRepoPages(); page++) {
            List<GitHubRepo> batch = rest.get()
                    .uri("/user/repos?per_page={n}&sort=updated&page={p}", PAGE_SIZE, page)
                    .headers(h -> h.setBearerAuth(token))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() { });
            if (batch == null || batch.isEmpty()) {
                break;
            }
            all.addAll(batch);
            if (batch.size() < PAGE_SIZE) {
                break;
            }
        }
        return all;
    }

    public GitHubRepo getRepo(String token, String owner, String name) {
        return rest.get()
                .uri("/repos/{o}/{r}", owner, name)
                .headers(h -> h.setBearerAuth(token))
                .retrieve()
                .body(GitHubRepo.class);
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    record Commit(String sha) {
    }

    public String headSha(String token, String owner, String name, String branch) {
        Commit c = rest.get()
                .uri("/repos/{o}/{r}/commits/{ref}", owner, name, branch)
                .headers(h -> h.setBearerAuth(token))
                .retrieve()
                .body(Commit.class);
        if (c == null || c.sha() == null) {
            throw new GitHubException(502, "No commit SHA for " + owner + "/" + name + "@" + branch);
        }
        return c.sha();
    }

    /** Streams the tarball at {@code sha} straight into {@code targetDir} (no temp archive on disk). */
    public TarballExtractor.Result downloadAndExtract(String token, String owner, String name, String sha, Path targetDir) {
        long start = System.nanoTime();
        TarballExtractor.Result result = rest.get()
                .uri("/repos/{o}/{r}/tarball/{sha}", owner, name, sha)
                .headers(h -> h.setBearerAuth(token))
                .exchange((req, res) -> {
                    if (res.getStatusCode().isError()) {
                        throw toException(res);
                    }
                    try {
                        return extractor.extract(res.getBody(), targetDir);
                    } catch (IOException e) {
                        throw new UncheckedIOException("Failed to extract tarball for " + owner + "/" + name, e);
                    }
                });
        log.info("Downloaded {}/{}@{}: files={} skipped={} bytes={} in {} ms", owner, name, sha.substring(0, 7),
                result.filesWritten(), result.entriesSkipped(), result.bytesWritten(),
                (System.nanoTime() - start) / 1_000_000);
        return result;
    }

    private static GitHubException toException(ClientHttpResponse res) throws IOException {
        int status = res.getStatusCode().value();
        String body = new String(res.getBody().readNBytes(300), StandardCharsets.UTF_8);
        String message = switch (status) {
            case 401 -> "GitHub rejected the access token; sign in again";
            case 403 -> "GitHub denied access (rate limit or permissions)";
            case 404 -> "Repository or ref not found on GitHub";
            default -> "GitHub returned HTTP " + status;
        };
        log.debug("GitHub error body: {}", body);
        return new GitHubException(status, message);
    }
}
