package dev.repopilot.github;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.web.client.RestClient;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import dev.repopilot.config.GitHubProperties;
import dev.repopilot.config.IndexingProperties;

class GitHubClientTest {

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    @TempDir
    Path tmp;

    private GitHubClient client;

    @BeforeEach
    void setUp() {
        var props = new GitHubProperties(wm.baseUrl(), Duration.ofSeconds(5), Duration.ofSeconds(5), 10_000_000, 3);
        var indexing = new IndexingProperties(512_000, 2000, 60, 10, 150);
        client = new GitHubClient(RestClient.builder(), props, indexing);
    }

    @Test
    void listReposSendsTokenAndMapsFields() {
        wm.stubFor(get(urlPathEqualTo("/user/repos")).willReturn(okJson("""
                [{"id": 1, "name": "demo", "full_name": "acme/demo", "owner": {"login": "acme"},
                  "private": true, "description": "A demo", "language": "Java",
                  "default_branch": "main", "updated_at": "2026-11-30T10:00:00Z", "extra": 1}]
                """)));

        var repos = client.listRepos("tok-123");

        assertThat(repos).singleElement().satisfies(r -> {
            assertThat(r.ownerLogin()).isEqualTo("acme");
            assertThat(r.name()).isEqualTo("demo");
            assertThat(r.isPrivate()).isTrue();
            assertThat(r.defaultBranch()).isEqualTo("main");
            assertThat(r.updatedAt()).hasToString("2026-11-30T10:00:00Z");
        });
        wm.verify(getRequestedFor(urlPathEqualTo("/user/repos"))
                .withHeader("Authorization", equalTo("Bearer tok-123"))
                .withHeader("X-GitHub-Api-Version", equalTo("2022-11-28"))
                .withQueryParam("per_page", equalTo("100"))
                .withQueryParam("sort", equalTo("updated"))
                .withQueryParam("page", equalTo("1")));
    }

    @Test
    void listReposFollowsPagesUntilShortPage() {
        String full = IntStream.range(0, 100)
                .mapToObj(i -> "{\"id\": %d, \"name\": \"r%d\", \"owner\": {\"login\": \"acme\"}}".formatted(i, i))
                .collect(Collectors.joining(",", "[", "]"));
        wm.stubFor(get(urlPathEqualTo("/user/repos")).withQueryParam("page", equalTo("1")).willReturn(okJson(full)));
        wm.stubFor(get(urlPathEqualTo("/user/repos")).withQueryParam("page", equalTo("2"))
                .willReturn(okJson("[{\"id\": 999, \"name\": \"last\", \"owner\": {\"login\": \"acme\"}}]")));

        assertThat(client.listRepos("t")).hasSize(101);
    }

    @Test
    void getRepoAndHeadSha() {
        wm.stubFor(get("/repos/acme/demo").willReturn(okJson("""
                {"id": 1, "name": "demo", "owner": {"login": "acme"}, "default_branch": "develop"}""")));
        wm.stubFor(get("/repos/acme/demo/commits/develop").willReturn(okJson("""
                {"sha": "0123456789abcdef0123456789abcdef01234567", "commit": {}}""")));

        assertThat(client.getRepo("t", "acme", "demo").defaultBranch()).isEqualTo("develop");
        assertThat(client.headSha("t", "acme", "demo", "develop")).isEqualTo("0123456789abcdef0123456789abcdef01234567");
    }

    @Test
    void mapsErrorStatusToGitHubException() {
        wm.stubFor(get("/repos/acme/missing").willReturn(aResponse().withStatus(404).withBody("{\"message\":\"Not Found\"}")));
        wm.stubFor(get("/user/repos?per_page=100&sort=updated&page=1").willReturn(aResponse().withStatus(401)));

        assertThatThrownBy(() -> client.getRepo("t", "acme", "missing"))
                .isInstanceOfSatisfying(GitHubException.class, e -> assertThat(e.status()).isEqualTo(404));
        assertThatThrownBy(() -> client.listRepos("bad"))
                .isInstanceOfSatisfying(GitHubException.class, e -> assertThat(e.status()).isEqualTo(401));
    }

    @Test
    void downloadsTarballThroughRedirectAndExtracts() throws Exception {
        byte[] tgz = new TarballFixtures()
                .dir("acme-demo-0123456/")
                .file("acme-demo-0123456/src/Main.java", "class Main {}\n")
                .file("acme-demo-0123456/docs/guide.md", "# Guide\n")
                .build();
        String sha = "0123456789abcdef0123456789abcdef01234567";
        wm.stubFor(get("/repos/acme/demo/tarball/" + sha).willReturn(aResponse()
                .withStatus(302).withHeader("Location", wm.baseUrl() + "/codeload/acme/demo/legacy.tar.gz/" + sha)));
        wm.stubFor(get("/codeload/acme/demo/legacy.tar.gz/" + sha).willReturn(aResponse()
                .withHeader("Content-Type", "application/x-gzip").withBody(tgz)));

        var result = client.downloadAndExtract("t", "acme", "demo", sha, tmp);

        assertThat(result.filesWritten()).isEqualTo(2);
        assertThat(Files.readString(tmp.resolve("src/Main.java"))).isEqualTo("class Main {}\n");
        assertThat(tmp.resolve("docs/guide.md")).exists();
    }

    @Test
    void tarballNotFoundThrows() {
        wm.stubFor(get(urlPathEqualTo("/repos/acme/demo/tarball/deadbeef")).willReturn(aResponse().withStatus(404)));

        assertThatThrownBy(() -> client.downloadAndExtract("t", "acme", "demo", "deadbeef", tmp))
                .isInstanceOfSatisfying(GitHubException.class, e -> assertThat(e.status()).isEqualTo(404));
    }
}
