package com.apv.chronotrack.localdev;

import com.apv.chronotrack.ChronoTrackApplication;
import org.springframework.boot.SpringApplication;

/**
 * Starts the backend on http://localhost:8080 with an in-memory database and demo data,
 * so the application can be tried end to end without PostgreSQL, Stripe, e-mail or Cloudinary.
 *
 * This class lives in the test sources: it is never part of the deployed application.
 *
 * Run it from the IDE, or with:
 *   mvnw spring-boot:test-run -Dspring-boot.run.main-class=com.apv.chronotrack.localdev.LocalDevApplication
 *
 * Demo sign-in details are in {@link LocalDevSeeder}.
 */
public class LocalDevApplication {

    public static void main(String[] args) {
        setDefault("DB_URL", "jdbc:h2:mem:jornixs;DB_CLOSE_DELAY=-1");
        setDefault("DB_USERNAME", "sa");
        setDefault("DB_PASSWORD", "");
        setDefault("SCHEMA", "PUBLIC");
        // Local-only signing key (Base64). Never use it outside this demo.
        setDefault("JWT_SECRET_KEY", "bG9jYWwtZGVtby1vbmx5LXNpZ25pbmcta2V5LWZvci1qb3JuaXhzLWRldi0wMTIzNDU2Nzg5");
        // Nothing listens there: e-mails of the demo go nowhere
        setDefault("spring.mail.host", "localhost");
        setDefault("spring.mail.port", "1025");
        setDefault("SPRING_MAIL_USERNAME", "demo@localhost");
        setDefault("SPRING_MAIL_PASSWORD", "not-used");
        setDefault("FRONTEND_BASE_URL", "http://localhost:4200");
        setDefault("STRIPE_API_SECRET_KEY", "sk_test_not_used_locally");
        setDefault("STRIPE_WEBHOOK", "whsec_not_used_locally");
        setDefault("CLOUDINARY_CLOUD_NAME", "local");
        setDefault("CLOUDINARY_API_KEY", "0");
        setDefault("CLOUDINARY_API_SECRET", "not-used");
        setDefault("PLATFORM_ADMIN_EMAILS", LocalDevSeeder.OWNER_EMAIL);
        setDefault("spring.jpa.show-sql", "false");
        setDefault("spring.devtools.restart.enabled", "false");

        SpringApplication application = new SpringApplication(ChronoTrackApplication.class);
        application.setAdditionalProfiles(LocalDevSeeder.PROFILE);
        application.run(args);
    }

    private static void setDefault(String key, String value) {
        if (System.getProperty(key) == null && System.getenv(key) == null) {
            System.setProperty(key, value);
        }
    }
}
