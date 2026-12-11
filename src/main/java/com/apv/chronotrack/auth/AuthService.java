package com.apv.chronotrack.auth;

import com.apv.chronotrack.DTO.*;
import com.apv.chronotrack.models.*;
import com.apv.chronotrack.repository.*;
import com.apv.chronotrack.service.AuditService;
import com.apv.chronotrack.service.CompanyAccess;
import com.apv.chronotrack.service.EmailService;
import com.apv.chronotrack.service.PlanCatalog;
import com.apv.chronotrack.service.ScanDeviceService;
import com.apv.chronotrack.service.StripeGateway;
import com.apv.chronotrack.service.W4Service;
import com.apv.chronotrack.utils.Emails;
import com.apv.chronotrack.utils.JwtService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.stripe.exception.StripeException;
import jakarta.persistence.EntityNotFoundException;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.math.BigDecimal;

@Service
@RequiredArgsConstructor
public class AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthService.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;
    private final ObjectMapper objectMapper;
    private final CompanyRepository companyRepository;
    private final EmailService emailService;
    private final RegistrationInvitationRepository invitationRepository; // <-- Añadir dependencia
    private final WorkLocationRepository workLocationRepository; // <-- Añadir dependencia
    private final UserWorkAssignmentRepository assignmentRepository;
    private final AuditService auditService;
    private final ScanDeviceService scanDeviceService;
    private final CompanyAccess companyAccess;
    private final Clock clock;
    private final StripeGateway stripeGateway;
    /**
     * Inicia el proceso de registro de un nuevo trabajador.
     * Este método es llamado por un administrador.
     * @param request Contiene el email y la tarifa por hora del nuevo empleado.
     */
    @Transactional
    public void inviteUser(InviteRequest request) {
        // 1. Obtiene al administrador autenticado que realiza la acción.
        User principalAdmin = (User) SecurityContextHolder.getContext().getAuthentication().getPrincipal();
        User admin = userRepository.findById(principalAdmin.getId())
                .orElseThrow(() -> new UsernameNotFoundException("Administrator user not found."));
        Company adminCompany = admin.getCompany();
        long currentWorkerCount = userRepository.countByCompanyAndRole_RoleName(adminCompany, RoleName.ROLE_TRABAJADOR);
        int planLimit = PlanCatalog.workerLimit(adminCompany.getSubscriptionPlan());

        if (currentWorkerCount >= planLimit) {
            throw new IllegalStateException("You have reached the limit of " + planLimit + " workers for your plan '" + adminCompany.getSubscriptionPlan() + "'. Please upgrade your subscription.");
        }
        // 2. Valida que el email no esté ya en uso.
        if (userRepository.findByEmail(request.getEmail()).isPresent()) {
            throw new IllegalStateException("Email is already registered.");
        }

        // 3. Obtiene el rol por defecto para un nuevo empleado.
        Role workerRole = roleRepository.findByRoleName(RoleName.ROLE_TRABAJADOR)
                .orElseThrow(() -> new IllegalStateException("WORKER role not found in database."));

        String token = UUID.randomUUID().toString();
        LocalDateTime expiryDate = LocalDateTime.now().plusDays(1);

        if (adminCompany.getSubscriptionStatus() == SubscriptionStatus.CANCELED && !companyAccess.hasFreeAccess(adminCompany)) {
            // Aquí podrías añadir una lógica más compleja para ver si la fecha de fin del período ya pasó
            throw new IllegalStateException("Your subscription has been canceled. You cannot add new workers.");
        }

        // 4. Crea la nueva entidad de usuario con un estado inactivo.
        var newUser = new User();
        newUser.setEmail(Emails.normalize(request.getEmail()));
        newUser.setHourlyRate(request.getHourlyRate());
        newUser.setWorkerType(request.getWorkerType() != null ? request.getWorkerType() : WorkerType.CONTRACTOR_1099);
        newUser.setCompany(adminCompany);
        newUser.setRole(workerRole);
        newUser.setPasswordHash("TEMPORAL_PASSWORD_PLACEHOLDER");
        newUser.setAccountActive(false);
        newUser.setRegistrationToken(token); // Guardamos el token
        newUser.setTokenExpiryDate(expiryDate); // La cuenta se activará cuando el usuario complete el registro.
        User savedUser = userRepository.save(newUser);
        if (request.getWorkLocationId() != null) {
            WorkLocation location = workLocationRepository.findById(request.getWorkLocationId())
                    .orElseThrow(() -> new EntityNotFoundException("Work location not found."));

            if (!location.getCompany().getId().equals(adminCompany.getId())) {
                throw new SecurityException("Access denied: invalid work location.");
            }

            // Creamos el nuevo registro de asignación
            UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
            assignment.setUser(savedUser);

            assignment.setWorkLocation(location);
            assignment.setCurrent(true); // Esta es su primera y actual asignación
            assignmentRepository.save(assignment);
        }
        emailService.sendRegistrationInvite(newUser.getEmail(), token, adminCompany.getCompanyName());
        auditService.logAction(
                admin,
                admin.getCompany(),
                "WORKER_INVITED",
                User.class.getSimpleName(),
                savedUser.getId(),
                "New worker invited: " + savedUser.getEmail()
        );
        // 5. Simula el envío del correo electrónico de invitación.
        // En una aplicación real, aquí se integraría un servicio de email (como SendGrid, AWS SES, etc.)
        // para enviar un enlace único al nuevo usuario.
        log.info("Sending registration invitation email to: {}", request.getEmail());
    }

    /**
     * Completa el registro de un trabajador que fue previamente invitado.
     * @param request Contiene todos los datos del perfil y del formulario W-9.
     * @return AuthResponse con el token JWT para el inicio de sesión automático.
     */
    @Transactional
    @SneakyThrows // Anotación de Lombok para manejar la excepción de objectMapper.writeValueAsString
    public AuthResponse completeRegistration(RegistrationCompletionRequest request) {
        // 1. Busca al usuario por el email proporcionado en la invitación.
        User user = userRepository.findByRegistrationToken(request.getToken())
                .orElseThrow(() -> new IllegalArgumentException("Invalid registration token."));

        if (user.getTokenExpiryDate().isBefore(LocalDateTime.now())) {
            throw new IllegalStateException("Registration token has expired.");
        }
        requireNotSuspended(user.getCompany());
        // 2. Actualiza los datos de perfil y acceso.
        user.setRegistrationToken(null);
        user.setTokenExpiryDate(null);
        user.setAccountActive(true);
        user.setFullName(request.getFullName());
        user.setPasswordHash(passwordEncoder.encode(request.getPassword()));
        user.setAccountActive(true); // ¡Importante! Activa la cuenta.

        if (user.isW2Employee()) {
            // 3a. W-2 employee: the registration form is the Form W-4.
            W4Data w4 = request.getW4();
            if (w4 == null) {
                throw new IllegalArgumentException("Form W-4 information is required for W-2 employees.");
            }
            w4.setSignedDate(LocalDate.now().toString());
            user.setFullName(W4Service.fullName(w4));
            user.setW4Data(objectMapper.writeValueAsString(w4));
            if (user.getHireDate() == null) {
                user.setHireDate(LocalDate.now());
            }
        } else {
            // 3b. 1099 contractor: structure the W-9 information.
            var w9Info = new W9Data(
                    request.getBusinessName(),
                    request.getTaxClassification(),
                    request.getExemptPayeeCode(),
                    request.getFatcaExemptionCode(),
                    request.getStreetAddress(),
                    request.getCityStateZip(),
                    request.getSsn(),
                    request.getEin()
            );

            // 4. Convierte el objeto W9Data a un String en formato JSON y lo guarda.
            String w9Json = objectMapper.writeValueAsString(w9Info);
            user.setW9Data(w9Json);
        }

        // 5. Guarda el usuario completamente actualizado en la base de datos.
        userRepository.save(user);

        // 6. Genera un token JWT para que el usuario inicie sesión inmediatamente.
        String jwtToken = jwtService.generateToken(user);
        return AuthResponse.builder().token(jwtToken).build();
    }

    /**
     * Tells the registration screen who is registering, so it can show the W-9 fields
     * (1099 contractor) or the W-4 fields (W-2 employee).
     */
    @Transactional(readOnly = true)
    public RegistrationInfoDto getRegistrationInfo(String token) {
        User user = userRepository.findByRegistrationToken(token)
                .orElseThrow(() -> new IllegalArgumentException("Invalid registration token."));
        if (user.getTokenExpiryDate() == null || user.getTokenExpiryDate().isBefore(LocalDateTime.now())) {
            throw new IllegalStateException("Registration token has expired.");
        }
        requireNotSuspended(user.getCompany()); // before the worker types anything
        return new RegistrationInfoDto(user.getEmail(), user.getCompany().getCompanyName(), user.getEffectiveWorkerType());
    }

    /**
     * Autentica a un usuario existente y devuelve un token JWT.
     * @param request Contiene el email y la contraseña del usuario.
     * @return AuthResponse con el token JWT.
     */
    public AuthResponse login(LoginRequest request) {
        // 1. Valida las credenciales contra la base de datos.
        // Si las credenciales son incorrectas, aquí se lanzará una excepción.
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword())
        );

        // 2. Si la autenticación es exitosa, busca al usuario.
        User user = userRepository.findByEmail(request.getEmail()).orElseThrow();

        // 2.1 Validar estado de suscripción/pago de la compañía
        validateCompanyCanLogin(user);
        userRepository.recordLogin(user.getId(), LocalDateTime.now(clock.withZone(ZoneOffset.UTC)).truncatedTo(ChronoUnit.MICROS));

        // 3. Genera y devuelve el token JWT.
        String jwtToken = jwtService.generateToken(user);
        return AuthResponse.builder().token(jwtToken).build();
    }
    /**
     * Registra una nueva compañía y su primer usuario administrador.
     * Esta operación es atómica gracias a @Transactional.
     * @param request Contiene los datos de la compañía y del administrador.
     * @return AuthResponse con el token JWT para el nuevo administrador.
     */
    @Transactional
    public AuthResponse registerCompanyAndAdmin(CompanyRegistrationRequest request) {
        RegistrationInvitation invitation = invitationRepository.findByToken(request.getToken())
                .orElseThrow(() -> new IllegalArgumentException("Invalid invitation token."));

        if (invitation.getExpiryDate().isBefore(LocalDateTime.now())) {
            throw new IllegalStateException("Invitation token has expired.");
        }

        if (!invitation.getEmail().trim().equalsIgnoreCase(Emails.normalize(request.getAdminEmail()))) {
            throw new SecurityException("Email does not match the invitation.");
        }
        // 1. Validate company (by EIN) and admin (by email) don't exist.
        if (companyRepository.findByEin(request.getEin()).isPresent()) {
            throw new IllegalStateException("A company with this EIN is already registered.");
        }
        if (userRepository.findByEmail(request.getAdminEmail()).isPresent()) {
            throw new IllegalStateException("A user with this email is already registered.");
        }

        String planId = invitation.getPlanId();
        String planName = getPlanNameFromPriceId(planId); // <-- Usaremos un método auxiliar

        // 2. Crear y guardar la nueva compañía.
        Company newCompany = new Company();
        newCompany.setCompanyName(request.getCompanyName());
        newCompany.setAddress(request.getCompanyAddress());
        newCompany.setPhoneNumber(request.getCompanyPhoneNumber());
        newCompany.setEin(request.getEin());
        newCompany.setSubscriptionPlan(planName);
        newCompany.setWorkLatitude(request.getWorkLatitude());
        newCompany.setWorkLongitude(request.getWorkLongitude());
        newCompany.setGeofenceRadiusMeters(request.getGeofenceRadiusMeters());
        newCompany.setStripeCustomerId(invitation.getStripeCustomerId());
        newCompany.setStripeSubscriptionId(invitation.getStripeSubscriptionId());
        newCompany.setSubscriptionStatus(statusAtRegistration(invitation));
        newCompany.setSubscriptionPlan(planName);
        newCompany.setPlanPriceId(planId);
        newCompany.setFreeAccessUntil(invitation.getFreeAccessUntil());
        newCompany.setLogoUrl(request.getLogoUrl());
        Company savedCompany = companyRepository.save(newCompany);

        // 3. Obtener el rol de Administrador.
        Role adminRole = roleRepository.findByRoleName(RoleName.ROLE_ADMINISTRADOR)
                .orElseThrow(() -> new IllegalStateException("ADMINISTRATOR role not found."));

        // 4. Crear el usuario administrador y asociarlo a la nueva compañía.
        User adminUser = new User();
        adminUser.setFullName(request.getAdminFullName());
        adminUser.setEmail(Emails.normalize(request.getAdminEmail()));
        adminUser.setPasswordHash(passwordEncoder.encode(request.getAdminPassword()));
        adminUser.setCompany(savedCompany); // ¡Vinculación clave!
        adminUser.setRole(adminRole);
        //adminUser.setTermsAccepted(true);
        adminUser.setTermsAcceptanceDate(LocalDateTime.now());
        adminUser.setAccountActive(true);
        // El valor por hora no aplica para el admin, podría ser 0 o nulo.
        adminUser.setHourlyRate(BigDecimal.ZERO);
        invitationRepository.delete(invitation);
        userRepository.save(adminUser);

        // 5. Generar y devolver el token JWT para el nuevo administrador.
        String jwtToken = jwtService.generateToken(adminUser);
        return AuthResponse.builder().token(jwtToken).build();
    }

    @Transactional
    public void requestPasswordReset(String email) {
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new UsernameNotFoundException("No user found with that email."));

        String token = UUID.randomUUID().toString();
        user.setPasswordResetToken(token);
        user.setPasswordResetTokenExpiry(LocalDateTime.now().plusHours(1)); // El token es válido por 1 hora

        userRepository.save(user);
        emailService.sendPasswordResetEmail(user.getEmail(), token);
    }

    @Transactional
    public void performPasswordReset(String token, String newPassword) {
        User user = userRepository.findByPasswordResetToken(token) // <-- Necesitaremos añadir este método al repositorio
                .orElseThrow(() -> new IllegalArgumentException("Invalid or expired token."));

        if (user.getPasswordResetTokenExpiry().isBefore(LocalDateTime.now())) {
            throw new IllegalStateException("Password reset token has expired.");
        }

        user.setPasswordHash(passwordEncoder.encode(newPassword));
        // Limpiamos los tokens para que no se puedan reutilizar
        user.setPasswordResetToken(null);
        user.setPasswordResetTokenExpiry(null);

        // Flushed first, so rows are locked in the same order as a scan: the worker, then the phone
        userRepository.saveAndFlush(user);
        scanDeviceService.revokeAll(user);
    }

    /** What Stripe says; active if it cannot be asked, or there is nothing to ask about. */
    private SubscriptionStatus statusAtRegistration(RegistrationInvitation invitation) {
        if (invitation.getStripeSubscriptionId() != null) {
            try {
                return stripeGateway.subscription(invitation.getStripeSubscriptionId())
                        .map(subscription -> mapStripeStatus(subscription.status())).orElse(SubscriptionStatus.ACTIVE);
            } catch (StripeException | RuntimeException e) {
                log.warn("Could not ask Stripe for subscription {}: {}", invitation.getStripeSubscriptionId(), e.getMessage());
            }
        }
        return SubscriptionStatus.ACTIVE;
    }

    private String getPlanNameFromPriceId(String priceId) {
        String planName = PlanCatalog.nameOf(priceId);
        if (planName == null) {
            // Esto es útil para depurar: te dirá en la consola exactamente qué ID llegó
            log.warn("Unknown price ID received: {}", priceId);
            throw new IllegalArgumentException("Unrecognized price ID: " + priceId);
        }
        return planName;
    }

    /** @param company locked by the caller */
    @Transactional
    public void updateSubscriptionStatus(Company company, String status, String newPriceId) {
        // 1. Actualizar el estado
        // Mapeamos el string de Stripe a tu Enum o String local
        company.setSubscriptionStatus(mapStripeStatus(status));

        // 2. Si hubo cambio de plan (Upgrade/Downgrade), actualizamos la info del plan
        if (newPriceId != null && !newPriceId.equals(company.getPlanPriceId())) {
            company.setPlanPriceId(newPriceId);
            log.info("Plan updated for company: {}", company.getCompanyName());
        }

        // 3. The plan name (and the worker limit, which is derived from it) follows the price the customer pays.
        //    Checked on every update, not only when the price id changes, so a company whose name was left
        //    behind by an earlier plan change is corrected by its next subscription event.
        if (newPriceId != null) {
            String planName = PlanCatalog.nameOf(newPriceId);
            if (planName == null) {
                log.warn("Unknown price ID {} for company {}: keeping plan '{}'",
                        newPriceId, company.getCompanyName(), company.getSubscriptionPlan());
            } else if (!planName.equals(company.getSubscriptionPlan())) {
                log.info("Subscription plan for company {} changed from '{}' to '{}'",
                        company.getCompanyName(), company.getSubscriptionPlan(), planName);
                company.setSubscriptionPlan(planName);
            }
        }

        companyRepository.save(company);
    }

    // Helper para convertir el status de Stripe a tu formato
    private SubscriptionStatus mapStripeStatus(String stripeStatus) {
        if (stripeStatus == null) return SubscriptionStatus.INACTIVE;

        switch (stripeStatus.toLowerCase()) {
            case "active":
                return SubscriptionStatus.ACTIVE;
            case "trialing":
                return SubscriptionStatus.TRIALING; // O ACTIVE si prefieres tratarlos igual
            case "canceled":
                return SubscriptionStatus.CANCELED;
            case "past_due":
            case "unpaid":
                return SubscriptionStatus.PAST_DUE;
            default:
                return SubscriptionStatus.INACTIVE;
        }
    }

    private void validateCompanyCanLogin(User user) {
        Company company = user.getCompany();

        if (company == null) {
            throw new IllegalStateException("No company associated with your account.");
        }

        // Workers of a suspended company keep recording the hours their employer owes them
        if (user.getRole().getRoleName() == RoleName.ROLE_ADMINISTRADOR) {
            requireNotSuspended(company);
        }

        if (companyAccess.hasFreeAccess(company)) {
            return;
        }

        SubscriptionStatus status = company.getSubscriptionStatus();
        boolean hasValidStatus = status == SubscriptionStatus.ACTIVE || status == SubscriptionStatus.TRIALING;

        // Si no tiene IDs de Stripe, tratamos la cuenta como no pagada/no activada.
        boolean hasStripeSubscription = company.getStripeCustomerId() != null && company.getStripeSubscriptionId() != null;

        if (!hasValidStatus || !hasStripeSubscription) {
            throw new IllegalStateException("Your company does not have an active subscription/payment. You must complete payment to log in.");
        }
    }

    private static void requireNotSuspended(Company company) {
        if (company.getSuspendedAt() != null) {
            throw CompanyAccess.suspended();
        }
    }
}
