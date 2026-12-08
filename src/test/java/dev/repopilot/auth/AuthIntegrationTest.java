package dev.repopilot.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.Cookie;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.test.web.servlet.MockMvc;

import dev.repopilot.IntegrationTest;
import dev.repopilot.TestUsers;

@IntegrationTest
class AuthIntegrationTest {

    @Autowired MockMvc mvc;
    @Autowired UserRepository users;
    @Autowired JdbcClient jdbc;
    @Autowired ClientRegistrationRepository registrations;

    @Test
    void apiRequiresAuthenticationWith401NotRedirect() throws Exception {
        mvc.perform(get("/api/me")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/github/repos")).andExpect(status().isUnauthorized());
    }

    @Test
    void oauthLoginEntryPointRedirectsToGitHub() throws Exception {
        mvc.perform(get("/oauth2/authorization/github"))
                .andExpect(status().is3xxRedirection())
                .andExpect(header().string("Location",
                        org.hamcrest.Matchers.startsWith("https://github.com/login/oauth/authorize")))
                .andExpect(header().string("Location", org.hamcrest.Matchers.containsString("scope=read:user%20repo")));
    }

    @Test
    void meReturnsCurrentUserAndSetsCsrfCookie() throws Exception {
        mvc.perform(get("/api/me").with(TestUsers.login(registrations, 42, 1001, "octocat")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(42))
                .andExpect(jsonPath("$.login").value("octocat"))
                .andExpect(jsonPath("$.avatarUrl").value("https://avatars.example/octocat"))
                .andExpect(cookie().exists("XSRF-TOKEN"))
                .andExpect(cookie().httpOnly("XSRF-TOKEN", false));
    }

    /** The SPA flow: read the XSRF-TOKEN cookie, echo it back in the X-XSRF-TOKEN header. */
    @Test
    void stateChangingRequestsNeedCsrfToken() throws Exception {
        var user = TestUsers.login(registrations, 42, 1001, "octocat");
        Cookie xsrf = mvc.perform(get("/api/me").with(user)).andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertThat(xsrf).isNotNull();

        mvc.perform(post("/api/logout").with(user)).andExpect(status().isForbidden());
        mvc.perform(post("/api/logout").with(user).cookie(xsrf).header("X-XSRF-TOKEN", "wrong"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/logout").with(user).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue()))
                .andExpect(status().isNoContent());
    }

    @Test
    void upsertIsIdempotentOnGithubIdAndRefreshesProfile() {
        long first = users.upsert(555, "old-login", "https://a/1");
        long second = users.upsert(555, "new-login", "https://a/2");

        assertThat(second).isEqualTo(first);
        Map<String, Object> row = jdbc.sql("SELECT login, avatar_url FROM app_user WHERE id = ?")
                .param(first).query().singleRow();
        assertThat(row).containsEntry("login", "new-login").containsEntry("avatar_url", "https://a/2");
    }

    @Test
    @SuppressWarnings("unchecked")
    void userServiceUpsertsAndExposesAppUserId() {
        OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate = mock(OAuth2UserService.class);
        when(delegate.loadUser(any())).thenReturn(new DefaultOAuth2User(
                List.of(new SimpleGrantedAuthority("OAUTH2_USER")),
                Map.of("id", 777, "login", "hubot", "avatar_url", "https://a/hubot"), "id"));
        var service = new GitHubOAuth2UserService(delegate, users);
        var request = new OAuth2UserRequest(registrations.findByRegistrationId("github"),
                new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "t", null, null));

        OAuth2User user = service.loadUser(request);

        long expectedId = jdbc.sql("SELECT id FROM app_user WHERE github_id = 777").query(Long.class).single();
        assertThat(CurrentUser.id(user)).isEqualTo(expectedId);
        assertThat(user.getName()).isEqualTo("777");
        assertThat((String) user.getAttribute("login")).isEqualTo("hubot");
    }
}
