package dev.repopilot.github;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

/** The subset of GitHub's repository JSON we use. */
@JsonIgnoreProperties(ignoreUnknown = true)
public record GitHubRepo(
        long id,
        String name,
        @JsonProperty("full_name") String fullName,
        Owner owner,
        @JsonProperty("private") boolean isPrivate,
        String description,
        String language,
        @JsonProperty("default_branch") String defaultBranch,
        @JsonProperty("updated_at") Instant updatedAt) {

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Owner(String login) {
    }

    public String ownerLogin() {
        return owner == null ? null : owner.login();
    }
}
