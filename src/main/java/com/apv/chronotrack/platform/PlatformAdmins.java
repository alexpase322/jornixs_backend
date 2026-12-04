package com.apv.chronotrack.platform;

import com.apv.chronotrack.models.PlatformAdmin;
import com.apv.chronotrack.repository.PlatformAdminRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Who may use the platform panel: the e-mails in the server's settings, and nobody else. Their rows
 * are created when the server starts. An e-mail taken off the list is refused from then on.
 */
@Component
public class PlatformAdmins implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(PlatformAdmins.class);

    private final PlatformAdminRepository adminRepository;
    private final Clock clock;
    final Set<String> emails = ConcurrentHashMap.newKeySet();

    public PlatformAdmins(@Value("${platform.admin.emails:}") String emails, PlatformAdminRepository adminRepository, Clock clock) {
        this.adminRepository = adminRepository;
        this.clock = clock;
        Arrays.stream(emails.split(",")).map(PlatformAdmins::normalize).filter(email -> email.contains("@")).forEach(this.emails::add);
    }

    public static String normalize(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    /** @param email in lower case */
    public boolean isAllowed(String email) {
        return emails.contains(email);
    }

    @Override
    public void run(String... args) {
        emails.forEach(this::create);
    }

    /** A problem here must not keep the whole application from starting. */
    void create(String email) {
        try {
            if (adminRepository.findByEmail(email).isEmpty()) {
                PlatformAdmin admin = new PlatformAdmin();
                admin.setEmail(email);
                admin.setCreatedAt(PlatformTime.now(clock));
                adminRepository.save(admin);
            }
        } catch (RuntimeException e) {
            log.error("Could not create a platform administrator: {}", e.getMessage(), e);
        }
    }
}
