package com.apv.chronotrack.auth;

import com.apv.chronotrack.DTO.InviteRequest;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.RegistrationInvitationRepository;
import com.apv.chronotrack.repository.RoleRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.service.AuditService;
import com.apv.chronotrack.service.CompanyAccess;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.ScanDeviceService;
import com.apv.chronotrack.service.StripeGateway;
import com.apv.chronotrack.utils.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Stripe reports a subscription change (customer.subscription.updated / deleted): the plan name, and the
 * worker limit that depends on it, must follow the price the customer actually pays.
 */
class AuthServiceSubscriptionPlanTest {

    private static final String CUSTOMER = "cus_test";

    // The Stripe price ids AuthService knows about
    private static final String ENTREPRENEUR_MONTHLY = "price_1SIeqOLfOYfy0olvCdtPv8oZ";
    private static final String ENTREPRENEUR_YEARLY = "price_1SagiALfOYfy0olvfnnDY34o";
    private static final String GROWTH_MONTHLY = "price_1SIesCLfOYfy0olvCw9ZgZur";
    private static final String GROWTH_YEARLY = "price_1SagsQLfOYfy0olvhHkTYtn4";
    private static final String CORPORATE_YEARLY = "price_1SaguNLfOYfy0olvwJPuazCO";

    private final UserRepository userRepository = mock(UserRepository.class);
    private final RoleRepository roleRepository = mock(RoleRepository.class);
    private final CompanyRepository companyRepository = mock(CompanyRepository.class);
    private final EmailService emailService = mock(EmailService.class);

    private AuthService authService;
    private Company company;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, roleRepository, mock(PasswordEncoder.class), mock(JwtService.class),
                mock(AuthenticationManager.class), new ObjectMapper(), companyRepository, emailService,
                mock(RegistrationInvitationRepository.class), mock(WorkLocationRepository.class),
                mock(UserWorkAssignmentRepository.class), mock(AuditService.class), mock(ScanDeviceService.class),
                mock(CompanyAccess.class), Clock.systemUTC(), mock(StripeGateway.class));

        company = new Company();
        company.setId(1L);
        company.setCompanyName("Test Co");
        company.setStripeCustomerId(CUSTOMER);
        company.setSubscriptionStatus(SubscriptionStatus.ACTIVE);
        company.setSubscriptionPlan("Entrepreneur");
        company.setPlanPriceId(ENTREPRENEUR_MONTHLY);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Changing plan in the Stripe portal updates the plan name, up or down")
    void planChangeUpdatesPlanName() {
        authService.updateSubscriptionStatus(company, "active", GROWTH_MONTHLY);
        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals(GROWTH_MONTHLY, company.getPlanPriceId());
        assertEquals(SubscriptionStatus.ACTIVE, company.getSubscriptionStatus());
        verify(companyRepository).save(company);

        authService.updateSubscriptionStatus(company, "active", CORPORATE_YEARLY);
        assertEquals("Corporate", company.getSubscriptionPlan());
        assertEquals(CORPORATE_YEARLY, company.getPlanPriceId());

        authService.updateSubscriptionStatus(company, "active", ENTREPRENEUR_YEARLY);
        assertEquals("Entrepreneur", company.getSubscriptionPlan());
        assertEquals(ENTREPRENEUR_YEARLY, company.getPlanPriceId());
    }

    @Test
    @DisplayName("After upgrading from Entrepreneur to Growth the company can invite its 11th worker")
    void workerLimitFollowsTheUpgrade() {
        User admin = new User();
        admin.setId(3L);
        admin.setEmail("admin@example.com");
        admin.setCompany(company);
        Role workerRole = new Role();
        workerRole.setRoleName(RoleName.ROLE_TRABAJADOR);

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(admin, null));
        when(userRepository.findById(3L)).thenReturn(Optional.of(admin));
        when(userRepository.countByCompanyAndRole_RoleName(company, RoleName.ROLE_TRABAJADOR)).thenReturn(10L);
        when(roleRepository.findByRoleName(RoleName.ROLE_TRABAJADOR)).thenReturn(Optional.of(workerRole));
        when(userRepository.save(any(User.class))).thenAnswer(invocation -> invocation.getArgument(0));

        InviteRequest request = new InviteRequest();
        request.setEmail("worker11@example.com");
        request.setHourlyRate(new BigDecimal("20.00"));

        // Entrepreneur allows 10 workers: the 11th invitation is refused
        assertThrows(IllegalStateException.class, () -> authService.inviteUser(request));
        verify(emailService, never()).sendRegistrationInvite(any(), any(), any());

        authService.updateSubscriptionStatus(company, "active", GROWTH_MONTHLY);

        // Growth allows 50
        assertDoesNotThrow(() -> authService.inviteUser(request));
        verify(emailService).sendRegistrationInvite(eq("worker11@example.com"), any(), eq("Test Co"));
    }

    @Test
    @DisplayName("Switching between monthly and yearly billing keeps the plan name and records the new price")
    void billingIntervalSwitchKeepsPlanName() {
        company.setSubscriptionPlan("Growth");
        company.setPlanPriceId(GROWTH_MONTHLY);

        authService.updateSubscriptionStatus(company, "active", GROWTH_YEARLY);
        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals(GROWTH_YEARLY, company.getPlanPriceId());

        authService.updateSubscriptionStatus(company, "active", GROWTH_MONTHLY);
        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals(GROWTH_MONTHLY, company.getPlanPriceId());
    }

    @Test
    @DisplayName("An unknown price id does not erase the plan name; the status is still updated")
    void unknownPriceKeepsPlanName() {
        company.setSubscriptionPlan("Growth");
        company.setPlanPriceId(GROWTH_MONTHLY);

        assertDoesNotThrow(() -> authService.updateSubscriptionStatus(company, "past_due", "price_not_one_of_ours"));

        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals("price_not_one_of_ours", company.getPlanPriceId());
        assertEquals(SubscriptionStatus.PAST_DUE, company.getSubscriptionStatus());
        verify(companyRepository).save(company);
    }

    @Test
    @DisplayName("A plan name left behind by an earlier plan change is corrected by the next subscription event")
    void staleNameIsCorrectedWhenPriceWasAlreadyStored() {
        // What the old code left after an upgrade: new price id stored, old plan name kept
        company.setSubscriptionPlan("Entrepreneur");
        company.setPlanPriceId(GROWTH_MONTHLY);

        authService.updateSubscriptionStatus(company, "active", GROWTH_MONTHLY);

        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals(GROWTH_MONTHLY, company.getPlanPriceId());
    }

    @Test
    @DisplayName("A cancellation arrives without a price id and leaves the plan name and price untouched")
    void cancellationKeepsPlanName() {
        company.setSubscriptionPlan("Growth");
        company.setPlanPriceId(GROWTH_YEARLY);

        authService.updateSubscriptionStatus(company, "canceled", null);

        assertEquals("Growth", company.getSubscriptionPlan());
        assertEquals(GROWTH_YEARLY, company.getPlanPriceId());
        assertEquals(SubscriptionStatus.CANCELED, company.getSubscriptionStatus());
    }
}
