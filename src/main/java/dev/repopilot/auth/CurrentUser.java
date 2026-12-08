package dev.repopilot.auth;

import org.springframework.security.oauth2.core.user.OAuth2User;

public final class CurrentUser {

    public static final String APP_USER_ID = "app_user_id";

    private CurrentUser() {
    }

    public static long id(OAuth2User principal) {
        Object id = principal.getAttribute(APP_USER_ID);
        if (!(id instanceof Number n)) {
            throw new IllegalStateException("Principal has no app user id");
        }
        return n.longValue();
    }
}
