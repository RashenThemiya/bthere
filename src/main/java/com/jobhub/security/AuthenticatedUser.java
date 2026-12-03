package com.jobhub.security;

import java.util.List;

public record AuthenticatedUser(
        Long id,
        String username,
        String email,
        String status,
        List<String> roles,
        /** The user_session behind this access token; null for tokens issued before session binding. */
        Long sessionId
) {
    public AuthenticatedUser(Long id, String username, String email, String status, List<String> roles) {
        this(id, username, email, status, roles, null);
    }
}
