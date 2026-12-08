package dev.repopilot.auth;

import java.util.HashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Service;

/**
 * Loads the GitHub profile, upserts {@code app_user}, and adds the app user id to the principal's
 * attributes under {@link CurrentUser#APP_USER_ID} so controllers don't need a lookup per request.
 */
@Service
public class GitHubOAuth2UserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    private static final Logger log = LoggerFactory.getLogger(GitHubOAuth2UserService.class);

    private final OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate;
    private final UserRepository users;

    @Autowired
    public GitHubOAuth2UserService(UserRepository users) {
        this(new DefaultOAuth2UserService(), users);
    }

    GitHubOAuth2UserService(OAuth2UserService<OAuth2UserRequest, OAuth2User> delegate, UserRepository users) {
        this.delegate = delegate;
        this.users = users;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest request) throws OAuth2AuthenticationException {
        OAuth2User gh = delegate.loadUser(request);
        long githubId = ((Number) gh.getAttributes().get("id")).longValue();
        String login = (String) gh.getAttributes().get("login");
        String avatar = (String) gh.getAttributes().get("avatar_url");

        long appUserId = users.upsert(githubId, login, avatar);
        log.info("User signed in: login={} appUserId={}", login, appUserId);

        Map<String, Object> attrs = new HashMap<>(gh.getAttributes());
        attrs.put(CurrentUser.APP_USER_ID, appUserId);
        String nameKey = request.getClientRegistration().getProviderDetails()
                .getUserInfoEndpoint().getUserNameAttributeName();
        return new DefaultOAuth2User(gh.getAuthorities(), attrs, nameKey);
    }
}
