package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.models.PlatformSession;
import com.apv.chronotrack.repository.PlatformAdminRepository;
import com.apv.chronotrack.repository.PlatformSessionRepository;
import com.apv.chronotrack.utils.ScanTokens;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;

/** Open sessions of the platform panel. The token is opaque: it says nothing and is good nowhere else. */
@Service
@RequiredArgsConstructor
public class PlatformSessionService {

    public static final Duration LIFETIME = Duration.ofHours(8);
    public static final Duration IDLE = Duration.ofMinutes(30);

    private static final int TOKEN_BITS = 256;
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9_-]{43}");
    /** Not written on every request. */
    private static final Duration TOUCH_EVERY = Duration.ofSeconds(30);
    private static final int USER_AGENT_LENGTH = 255;

    private final PlatformSessionRepository sessionRepository;
    private final PlatformAdminRepository adminRepository;
    private final PlatformAdmins admins;
    private final Clock clock;

    /** @param token not kept anywhere */
    public record Opened(String token, LocalDateTime expiresAt) {
    }

    @Transactional
    public Opened open(PlatformAdmin admin) {
        String token = ScanTokens.newToken(TOKEN_BITS);
        LocalDateTime now = PlatformTime.now(clock);
        PlatformSession session = new PlatformSession();
        session.setAdminId(admin.getId());
        session.setTokenHash(ScanTokens.sha256(token));
        session.setCreatedAt(now);
        session.setLastUsedAt(now);
        session.setExpiresAt(now.plus(LIFETIME));
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes request) {
            session.setIp(ClientIp.of(request.getRequest()));
            String userAgent = request.getRequest().getHeader("User-Agent");
            session.setUserAgent(userAgent != null && userAgent.length() > USER_AGENT_LENGTH
                    ? userAgent.substring(0, USER_AGENT_LENGTH) : userAgent);
        }
        sessionRepository.save(session);
        return new Opened(token, session.getExpiresAt());
    }

    /** Who this token belongs to, right now. Counts as use of the session. */
    @Transactional
    public Optional<PlatformPrincipal> authenticate(String token) {
        if (token == null || !TOKEN.matcher(token).matches()) {
            return Optional.empty();
        }
        LocalDateTime now = PlatformTime.now(clock);
        PlatformSession session = sessionRepository.findByTokenHash(ScanTokens.sha256(token))
                .filter(found -> isOpen(found, now))
                .orElse(null);
        PlatformAdmin admin = session == null ? null : allowedAdmin(session).orElse(null);
        if (admin == null) {
            return Optional.empty();
        }
        if (!session.getLastUsedAt().plus(TOUCH_EVERY).isAfter(now)) {
            sessionRepository.touch(session.getId(), now);
        }
        return Optional.of(new PlatformPrincipal(session.getId(), admin.getId(), admin.getEmail(), session.getExpiresAt()));
    }

    /** For a view of a company, which ends with the session it started from. Does not count as use. */
    @Transactional(readOnly = true)
    public boolean isOpen(long sessionId) {
        return sessionRepository.findById(sessionId)
                .filter(session -> isOpen(session, PlatformTime.now(clock)))
                .flatMap(this::allowedAdmin)
                .isPresent();
    }

    @Transactional(readOnly = true)
    public List<PlatformSession> listOpen(long adminId) {
        LocalDateTime now = PlatformTime.now(clock);
        return sessionRepository.findOpen(adminId, now, now.minus(IDLE));
    }

    /** @return false when it is not an open session of this administrator */
    @Transactional
    public boolean close(long sessionId, long adminId) {
        return sessionRepository.revoke(sessionId, adminId, PlatformTime.now(clock)) > 0;
    }

    @Transactional
    public void closeAll(long adminId) {
        sessionRepository.revokeAll(adminId, PlatformTime.now(clock));
    }

    private static boolean isOpen(PlatformSession session, LocalDateTime now) {
        return session.getRevokedAt() == null && session.getExpiresAt().isAfter(now) && session.getLastUsedAt().plus(IDLE).isAfter(now);
    }

    private Optional<PlatformAdmin> allowedAdmin(PlatformSession session) {
        return adminRepository.findById(session.getAdminId()).filter(admin -> admins.isAllowed(admin.getEmail()));
    }
}
