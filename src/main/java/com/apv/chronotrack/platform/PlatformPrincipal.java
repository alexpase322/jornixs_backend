package com.apv.chronotrack.platform;

import java.time.LocalDateTime;

/**
 * The signed-in platform owner, in {@code @AuthenticationPrincipal}. Not a UserDetails: it can never
 * be taken for a company user.
 */
public record PlatformPrincipal(long sessionId, long adminId, String email, LocalDateTime expiresAt) {
}
