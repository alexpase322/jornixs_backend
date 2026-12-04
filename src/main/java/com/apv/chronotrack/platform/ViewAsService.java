package com.apv.chronotrack.platform;

import com.apv.chronotrack.DTO.CompanyInfoDto;
import com.apv.chronotrack.exception.ApiException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.utils.JwtService;
import io.jsonwebtoken.Claims;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * The platform owner sees a company as its administrator does, and can change nothing. The token is
 * the administrator's, marked; everything it may reach is listed here.
 */
@Service
@RequiredArgsConstructor
public class ViewAsService {

    public static final Duration LIFETIME = Duration.ofMinutes(30);

    /** Claim with the platform session the view belongs to. */
    static final String SESSION_CLAIM = "view_as";
    static final String COMPANY_CLAIM = "view_as_company";

    private static final String VIEWING = ViewAsService.class.getName() + ".VIEWING";

    /** What an administrator's screens read. Nothing that is downloaded. */
    static final List<String> ALLOWED = List.of(
            "/api/admin/dashboard-stats",
            "/api/admin/workers",
            "/api/admin/workers/{id}",
            "/api/admin/workers/{id}/phones",
            "/api/admin/reports/consolidated-payroll",
            "/api/admin/reports/detailed-payroll/{id}",
            "/api/admin/company",
            "/api/admin/company/time-zone",
            "/api/admin/lunch-policy",
            "/api/admin/time-alerts",
            "/api/admin/pay-adjustments",
            "/api/admin/payroll/settings",
            "/api/admin/payroll/runs",
            "/api/admin/payroll/runs/{id}",
            "/api/admin/payroll/forms/941",
            "/api/admin/payroll/forms/940",
            "/api/admin/payroll/forms/w2",
            "/api/admin/year-end/1099-nec",
            "/api/admin/work-locations",
            "/api/admin/work-locations/{id}",
            "/api/admin/timesheets/submitted",
            "/api/timesheets");

    /** Refused even if the list above ever grows to include them. */
    static final List<String> DENIED = List.of(
            "/api/admin/workers/*/w4/**",
            "/api/admin/payroll/forms/*/pdf",
            "/api/admin/payroll/paystubs/**",
            "/api/admin/payroll/runs/*/paystubs/**",
            "/api/admin/work-locations/*/sign/**");

    private static final List<PathPatternRequestMatcher> ALLOWED_PATHS = matchers(ALLOWED);
    private static final List<PathPatternRequestMatcher> DENIED_PATHS = matchers(DENIED);

    private final CompanyRepository companyRepository;
    private final UserRepository userRepository;
    private final PlatformSessionService sessionService;
    private final PlatformAuditService auditService;
    private final JwtService jwtService;
    private final Clock clock;

    public record View(String token, LocalDateTime expiresAt, Long companyId, String companyName, String adminName) {
    }

    @Transactional
    public View open(PlatformPrincipal owner, Long companyId, String reason) {
        String why = PlatformReason.require(reason);
        Company company = companyRepository.findById(companyId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Company not found."));
        User admin = userRepository.findFirstByCompany_IdAndRole_RoleNameAndAccountActiveTrueOrderByIdAsc(companyId, RoleName.ROLE_ADMINISTRADOR)
                .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "NO_ADMIN", "This company has no active administrator."));
        LocalDateTime now = PlatformTime.now(clock);
        LocalDateTime expiresAt = now.plus(LIFETIME).isBefore(owner.expiresAt()) ? now.plus(LIFETIME) : owner.expiresAt();
        String token = jwtService.generateToken(Map.of(
                "authorities", admin.getAuthorities().stream().map(GrantedAuthority::getAuthority).toList(),
                SESSION_CLAIM, owner.sessionId(),
                COMPANY_CLAIM, companyId), admin, Duration.between(now, expiresAt).toMillis());
        auditService.record(owner.email(), PlatformAuditService.COMPANY_VIEWED, company, admin.getEmail(), why, null);
        return new View(token, expiresAt, companyId, company.getCompanyName(), admin.getFullName());
    }

    // --- Used by the JWT filter ---

    public static boolean isViewToken(Claims claims) {
        return claims.containsKey(SESSION_CLAIM) || claims.containsKey(COMPANY_CLAIM);
    }

    /** @return false when the view is over: the token then counts for nothing */
    public boolean start(Claims claims, UserDetails userDetails, HttpServletRequest request) {
        Number sessionId = claims.get(SESSION_CLAIM, Number.class);
        Number companyId = claims.get(COMPANY_CLAIM, Number.class);
        boolean valid = sessionId != null && companyId != null
                && userDetails instanceof User user
                && user.getRole().getRoleName() == RoleName.ROLE_ADMINISTRADOR
                && user.getCompany().getId() == companyId.longValue()
                && sessionService.isOpen(sessionId.longValue());
        if (valid) {
            request.setAttribute(VIEWING, true);
        }
        return valid;
    }

    public static boolean isViewing(HttpServletRequest request) {
        return request.getAttribute(VIEWING) != null;
    }

    /** GET only (HEAD is refused too), and only what is listed. */
    public static boolean permits(HttpServletRequest request) {
        return HttpMethod.GET.matches(request.getMethod())
                && DENIED_PATHS.stream().noneMatch(path -> path.matches(request))
                && ALLOWED_PATHS.stream().anyMatch(path -> path.matches(request));
    }

    public static ApiException readOnly() {
        return new ApiException(HttpStatus.FORBIDDEN, "READ_ONLY",
                "You are viewing this company. Nothing can be changed or downloaded here.");
    }

    /** The owner does not need the full numbers to see what the administrator sees. */
    public static void mask(CompanyInfoDto company) {
        company.setEin(masked(company.getEin()));
        company.setStripeCustomerId(masked(company.getStripeCustomerId()));
        company.setStripeSubscriptionId(masked(company.getStripeSubscriptionId()));
    }

    private static String masked(String text) {
        return text == null ? null : "****" + (text.length() > 4 ? text.substring(text.length() - 4) : "");
    }

    private static List<PathPatternRequestMatcher> matchers(List<String> patterns) {
        return patterns.stream().map(pattern -> PathPatternRequestMatcher.withDefaults().matcher(pattern)).toList();
    }
}
