package dev.repopilot;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.oauth2Login;

import java.util.List;
import java.util.Map;

import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OAuth2LoginRequestPostProcessor;

import dev.repopilot.auth.CurrentUser;

/** Builds a logged-in GitHub principal (with an authorized client for "github") for MockMvc. */
public final class TestUsers {

    private TestUsers() {
    }

    public static OAuth2LoginRequestPostProcessor login(ClientRegistrationRepository registrations, long appUserId,
                                                        long githubId, String login) {
        var user = new DefaultOAuth2User(
                List.of(new SimpleGrantedAuthority("OAUTH2_USER")),
                Map.of("id", githubId,
                        "login", login,
                        "avatar_url", "https://avatars.example/" + login,
                        CurrentUser.APP_USER_ID, appUserId),
                "id");
        return oauth2Login()
                .clientRegistration(registrations.findByRegistrationId("github"))
                .oauth2User(user);
    }
}
