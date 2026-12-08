package dev.repopilot.auth;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MeController {

    public record Me(long id, String login, String avatarUrl) {
    }

    @GetMapping("/api/me")
    Me me(@AuthenticationPrincipal OAuth2User principal) {
        return new Me(CurrentUser.id(principal), principal.getAttribute("login"), principal.getAttribute("avatar_url"));
    }
}
