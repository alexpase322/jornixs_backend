package com.apv.chronotrack.auth;

import com.apv.chronotrack.DTO.RegistrationCompletionRequest;
import com.apv.chronotrack.DTO.RegistrationInfoDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.DTO.W9Data;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.FilingStatus;
import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkerType;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** An invited worker completes registration: W-2 employees with Form W-4, 1099 contractors with W-9 data. */
class AuthServiceRegistrationTest {

    private static final String TOKEN = "invite-token";

    private final UserRepository userRepository = mock(UserRepository.class);
    private final PasswordEncoder passwordEncoder = mock(PasswordEncoder.class);
    private final JwtService jwtService = mock(JwtService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private AuthService authService;
    private User invited;

    @BeforeEach
    void setUp() {
        authService = new AuthService(userRepository, mock(RoleRepository.class), passwordEncoder, jwtService,
                mock(AuthenticationManager.class), objectMapper, mock(CompanyRepository.class), mock(EmailService.class),
                mock(RegistrationInvitationRepository.class), mock(WorkLocationRepository.class),
                mock(UserWorkAssignmentRepository.class), mock(AuditService.class), mock(ScanDeviceService.class),
                mock(CompanyAccess.class), Clock.systemUTC(), mock(StripeGateway.class));

        Company company = new Company();
        company.setId(1L);
        company.setCompanyName("Test Co");
        Role role = new Role();
        role.setRoleName(RoleName.ROLE_TRABAJADOR);

        invited = new User();
        invited.setId(7L);
        invited.setEmail("new.worker@example.com");
        invited.setCompany(company);
        invited.setRole(role);
        invited.setHourlyRate(new BigDecimal("22.00"));
        invited.setAccountActive(false);
        invited.setRegistrationToken(TOKEN);
        invited.setTokenExpiryDate(LocalDateTime.now().plusDays(1));

        when(userRepository.findByRegistrationToken(TOKEN)).thenReturn(Optional.of(invited));
        when(passwordEncoder.encode(any())).thenReturn("hashed");
        when(jwtService.generateToken(any())).thenReturn("jwt");
    }

    @Test
    @DisplayName("The registration screen is told whether the invitation is for a W-2 employee or a contractor")
    void registrationInfo() {
        invited.setWorkerType(WorkerType.EMPLOYEE_W2);
        RegistrationInfoDto info = authService.getRegistrationInfo(TOKEN);
        assertEquals(WorkerType.EMPLOYEE_W2, info.workerType());
        assertEquals("Test Co", info.companyName());
        assertEquals("new.worker@example.com", info.email());

        invited.setWorkerType(null);
        assertEquals(WorkerType.CONTRACTOR_1099, authService.getRegistrationInfo(TOKEN).workerType());

        invited.setTokenExpiryDate(LocalDateTime.now().minusMinutes(1));
        assertThrows(IllegalStateException.class, () -> authService.getRegistrationInfo(TOKEN));
        assertThrows(IllegalArgumentException.class, () -> authService.getRegistrationInfo("unknown"));
    }

    @Test
    @DisplayName("A W-2 employee registers with Form W-4: it is stored, the name comes from it, the account is activated")
    void w2EmployeeRegistersWithW4() throws Exception {
        invited.setWorkerType(WorkerType.EMPLOYEE_W2);
        W4Data w4 = new W4Data();
        w4.setFirstName("Ana");
        w4.setMiddleInitial("m");
        w4.setLastName("Lopez");
        w4.setStreetAddress("12 Palm St");
        w4.setCityStateZip("Tampa, FL 33602");
        w4.setSsn("456-78-9012");
        w4.setFilingStatus(FilingStatus.HEAD_OF_HOUSEHOLD);
        w4.setMultipleJobs(true);
        w4.setDependentsTotal(new BigDecimal("2200"));
        RegistrationCompletionRequest request = new RegistrationCompletionRequest();
        request.setToken(TOKEN);
        request.setPassword("a-strong-password");
        request.setW4(w4);

        assertEquals("jwt", authService.completeRegistration(request).getToken());

        assertTrue(invited.isAccountActive());
        assertNull(invited.getRegistrationToken());
        assertEquals("hashed", invited.getPasswordHash());
        assertEquals("Ana M. Lopez", invited.getFullName());
        assertEquals(LocalDate.now(), invited.getHireDate());
        assertNull(invited.getW9Data(), "a W-2 employee has no W-9");

        W4Data stored = objectMapper.readValue(invited.getW4Data(), W4Data.class);
        assertEquals("456-78-9012", stored.getSsn());
        assertEquals(FilingStatus.HEAD_OF_HOUSEHOLD, stored.getFilingStatus());
        assertTrue(stored.isMultipleJobs());
        assertEquals(0, new BigDecimal("2200").compareTo(stored.getDependentsTotal()));
        assertEquals(LocalDate.now().toString(), stored.getSignedDate());
    }

    @Test
    @DisplayName("A W-2 employee cannot finish registration without Form W-4")
    void w2EmployeeNeedsW4() {
        invited.setWorkerType(WorkerType.EMPLOYEE_W2);
        RegistrationCompletionRequest request = new RegistrationCompletionRequest();
        request.setToken(TOKEN);
        request.setPassword("a-strong-password");

        assertThrows(IllegalArgumentException.class, () -> authService.completeRegistration(request));
    }

    @Test
    @DisplayName("A 1099 contractor still registers with W-9 information, exactly as before")
    void contractorRegistersWithW9() throws Exception {
        invited.setWorkerType(WorkerType.CONTRACTOR_1099);
        RegistrationCompletionRequest request = new RegistrationCompletionRequest();
        request.setToken(TOKEN);
        request.setPassword("a-strong-password");
        request.setFullName("Pedro Ramirez");
        request.setStreetAddress("455 NW 2nd Ave");
        request.setCityStateZip("Miami, FL 33128");
        request.setSsn("345-67-8901");

        authService.completeRegistration(request);

        assertTrue(invited.isAccountActive());
        assertEquals("Pedro Ramirez", invited.getFullName());
        assertNull(invited.getW4Data(), "a contractor has no W-4");
        assertNotNull(invited.getW9Data());
        W9Data stored = objectMapper.readValue(invited.getW9Data(), W9Data.class);
        assertEquals("345-67-8901", stored.ssn());
        assertEquals("Miami, FL 33128", stored.cityStateZip());
        assertFalse(invited.isW2Employee());
    }
}
