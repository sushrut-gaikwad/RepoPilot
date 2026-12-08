package com.acme.shop.auth;

import java.io.IOException;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Authenticates every request that carries an {@code Authorization: Bearer <token>} header.
 * Requests to public paths pass through untouched; anything else without a valid token gets 401.
 */
public class JwtFilter extends HttpFilter {

    private static final String BEARER_PREFIX = "Bearer ";

    private final TokenService tokenService;

    public JwtFilter(TokenService tokenService) {
        this.tokenService = tokenService;
    }

    @Override
    protected void doFilter(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        if (isPublicPath(request.getRequestURI())) {
            chain.doFilter(request, response);
            return;
        }
        Optional<String> token = extractToken(request);
        if (token.isEmpty()) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Missing bearer token");
            return;
        }
        Optional<String> userId = tokenService.validate(token.get());
        if (userId.isEmpty()) {
            response.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Invalid or expired token");
            return;
        }
        request.setAttribute("userId", userId.get());
        chain.doFilter(request, response);
    }

    /** Reads the token from the Authorization header, if present. */
    static Optional<String> extractToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return Optional.empty();
        }
        return Optional.of(header.substring(BEARER_PREFIX.length()).trim());
    }

    static boolean isPublicPath(String path) {
        return path.equals("/health") || path.startsWith("/public/") || path.equals("/login");
    }
}
