package com.apv.chronotrack.localdev;

import com.apv.chronotrack.DTO.PayrollRunRequest;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.DTO.W9Data;
import com.apv.chronotrack.models.AdjustmentType;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.FilingStatus;
import com.apv.chronotrack.models.PayAdjustment;
import com.apv.chronotrack.models.PayFrequency;
import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.SubscriptionStatus;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.PayAdjustmentRepository;
import com.apv.chronotrack.repository.RoleRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import com.apv.chronotrack.service.PayrollService;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;

/**
 * Demo data for {@link LocalDevApplication}: one company, an administrator, three W-2
 * employees, one 1099 contractor, three weeks of clock-in records and one finalized payroll.
 * Only active under the "localdev" profile, which only LocalDevApplication turns on.
 */
@Component
@Profile(LocalDevSeeder.PROFILE)
@RequiredArgsConstructor
public class LocalDevSeeder {

    static final String PROFILE = "localdev";

    // --- Demo sign-in details (local in-memory database only) ---
    public static final String ADMIN_EMAIL = "admin@demo.test";
    public static final String EMPLOYEE_EMAIL = "maria@demo.test";
    public static final String DEMO_PASSWORD = "Jornixs-Demo-2026";
    /** Open /complete-registration?token=... with these to try the registration screens. */
    public static final String W2_INVITE_TOKEN = "demo-invite-w2";
    public static final String CONTRACTOR_INVITE_TOKEN = "demo-invite-1099";

    private static final Logger log = LoggerFactory.getLogger(LocalDevSeeder.class);

    private final CompanyRepository companyRepository;
    private final RoleRepository roleRepository;
    private final UserRepository userRepository;
    private final WorkWeekRepository workWeekRepository;
    private final TimeLogRepository timeLogRepository;
    private final WeeklyTimesheetRepository timesheetRepository;
    private final WorkLocationRepository workLocationRepository;
    private final UserWorkAssignmentRepository assignmentRepository;
    private final PayAdjustmentRepository adjustmentRepository;
    private final PayrollService payrollService;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    @EventListener(ApplicationReadyEvent.class)
    public void seed() throws Exception {
        if (userRepository.findByEmail(ADMIN_EMAIL).isPresent()) {
            return;
        }

        Company company = new Company();
        company.setCompanyName("Demo Cleaning Co LLC");
        company.setAddress("100 Example Ave, Suite 300, Miami, FL 33131, USA");
        company.setPhoneNumber("(305) 555-0100");
        company.setEin("12-3456789");
        company.setSubscriptionPlan("Growth");
        company.setSubscriptionStatus(SubscriptionStatus.ACTIVE);
        company.setStripeCustomerId("cus_local_demo");
        company.setStripeSubscriptionId("sub_local_demo");
        company.setPayFrequency(PayFrequency.WEEKLY);
        company.setStateCode("FL");
        company.setStateEmployerId("1234567");
        company.setSutaRate(new BigDecimal("2.7"));
        company.setSutaWageBase(new BigDecimal("7000"));
        company = companyRepository.save(company);

        Role adminRole = roleRepository.findByRoleName(RoleName.ROLE_ADMINISTRADOR).orElseThrow();
        Role workerRole = roleRepository.findByRoleName(RoleName.ROLE_TRABAJADOR).orElseThrow();

        User admin = user(company, adminRole, ADMIN_EMAIL, "Ana Admin", null, "0");
        admin = userRepository.save(admin);

        User maria = user(company, workerRole, EMPLOYEE_EMAIL, "Maria L. Gomez", WorkerType.EMPLOYEE_W2, "20.00");
        maria.setW4Data(objectMapper.writeValueAsString(
                w4("Maria", "L", "Gomez", "78 SW 7th St Apt 4", "Miami, FL 33130", "123-45-6789", FilingStatus.SINGLE_OR_MFS, null)));
        maria.setHireDate(LocalDate.now().minusMonths(8));
        maria = userRepository.save(maria);

        User carlos = user(company, workerRole, "carlos@demo.test", "Carlos Perez", WorkerType.EMPLOYEE_W2, "30.00");
        carlos.setW4Data(objectMapper.writeValueAsString(
                w4("Carlos", null, "Perez", "910 Coral Way", "Miami, FL 33145", "234-56-7890", FilingStatus.MARRIED_JOINTLY, new BigDecimal("4400"))));
        carlos.setHireDate(LocalDate.now().minusMonths(5));
        carlos = userRepository.save(carlos);

        // W-2 employee who has not handed in a Form W-4 yet
        User luis = user(company, workerRole, "luis@demo.test", "Luis Torres", WorkerType.EMPLOYEE_W2, "18.00");
        luis = userRepository.save(luis);

        User pedro = user(company, workerRole, "pedro@demo.test", "Pedro Ramirez", WorkerType.CONTRACTOR_1099, "25.00");
        pedro.setW9Data(objectMapper.writeValueAsString(
                new W9Data(null, "Individual", null, null, "455 NW 2nd Ave", "Miami, FL 33128", "345-67-8901", null)));
        pedro = userRepository.save(pedro);

        // Two workplaces, so reports and payroll can be split by workplace
        WorkLocation north = workplace(company, "North site", "200 Example Blvd, Miami, FL 33132", 25.7850, -80.1900);
        WorkLocation south = workplace(company, "South site", "50 Sample St, Miami, FL 33130", 25.7650, -80.1950);
        assign(maria, north);
        assign(luis, north);
        assign(carlos, south);
        assign(pedro, south);

        // Invited workers who have not registered yet
        userRepository.save(invited(company, workerRole, "new.employee@demo.test", WorkerType.EMPLOYEE_W2, "22.00", W2_INVITE_TOKEN));
        userRepository.save(invited(company, workerRole, "new.contractor@demo.test", WorkerType.CONTRACTOR_1099, "28.00", CONTRACTOR_INVITE_TOKEN));

        // The last three complete work weeks (Monday to Sunday)
        LocalDate lastMonday = LocalDate.now().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).minusWeeks(1);
        WorkWeek oldest = week(company, lastMonday.minusWeeks(2));
        WorkWeek middle = week(company, lastMonday.minusWeeks(1));
        WorkWeek newest = week(company, lastMonday);

        for (WorkWeek week : List.of(oldest, middle, newest)) {
            // The most recent week is still waiting for approval
            TimesheetStatus status = week == newest ? TimesheetStatus.SUBMITTED : TimesheetStatus.APPROVED;
            logWeek(maria, week, 9, status);   // 45 hours: 5 of overtime
            logWeek(carlos, week, 8, status);  // 40 hours
            logWeek(luis, week, 6, status);    // 30 hours
            logWeek(pedro, week, 8, status);   // 40 hours (1099: not part of W-2 payroll)
        }

        // Other income and a deduction for the contractor, inside the oldest week
        adjust(company, pedro, oldest.getStartDate().plusDays(4), AdjustmentType.EARNING, "Tips", "60.00");
        adjust(company, pedro, oldest.getStartDate().plusDays(4), AdjustmentType.DEDUCTION, "Uniform", "25.00");

        // One payroll already finalized, so History, pay stubs and tax forms have data
        PayrollRunRequest request = new PayrollRunRequest();
        request.setPeriodStart(oldest.getStartDate());
        request.setPeriodEnd(oldest.getEndDate());
        request.setPayDate(oldest.getEndDate().plusDays(5));
        payrollService.finalizeRun(admin, request);

        log.info("Local demo data ready. Sign-in details are in LocalDevSeeder.java");
    }

    private User user(Company company, Role role, String email, String fullName, WorkerType type, String hourlyRate) {
        User user = new User();
        user.setCompany(company);
        user.setRole(role);
        user.setEmail(email);
        user.setFullName(fullName);
        user.setWorkerType(type);
        user.setHourlyRate(new BigDecimal(hourlyRate));
        user.setPasswordHash(passwordEncoder.encode(DEMO_PASSWORD));
        user.setAccountActive(true);
        return user;
    }

    private WorkLocation workplace(Company company, String name, String address, double latitude, double longitude) {
        WorkLocation location = new WorkLocation();
        location.setCompany(company);
        location.setName(name);
        location.setAddress(address);
        location.setLatitude(latitude);
        location.setLongitude(longitude);
        location.setGeofenceRadiusMeters(150.0);
        return workLocationRepository.save(location);
    }

    private void assign(User worker, WorkLocation location) {
        UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
        assignment.setUser(worker);
        assignment.setWorkLocation(location);
        assignment.setCurrent(true);
        assignmentRepository.save(assignment);
    }

    private void adjust(Company company, User worker, LocalDate date, AdjustmentType type, String description, String amount) {
        PayAdjustment adjustment = new PayAdjustment();
        adjustment.setCompany(company);
        adjustment.setUser(worker);
        adjustment.setDate(date);
        adjustment.setType(type);
        adjustment.setDescription(description);
        adjustment.setAmount(new BigDecimal(amount));
        adjustmentRepository.save(adjustment);
    }

    private User invited(Company company, Role role, String email, WorkerType type, String hourlyRate, String token) {
        User user = user(company, role, email, null, type, hourlyRate);
        user.setPasswordHash("TEMPORAL_PASSWORD_PLACEHOLDER");
        user.setAccountActive(false);
        user.setRegistrationToken(token);
        user.setTokenExpiryDate(LocalDateTime.now().plusDays(30));
        return user;
    }

    private static W4Data w4(String first, String initial, String last, String street, String cityStateZip,
                             String ssn, FilingStatus status, BigDecimal childrenCredit) {
        W4Data w4 = new W4Data();
        w4.setFirstName(first);
        w4.setMiddleInitial(initial);
        w4.setLastName(last);
        w4.setStreetAddress(street);
        w4.setCityStateZip(cityStateZip);
        w4.setSsn(ssn);
        w4.setFilingStatus(status);
        w4.setQualifyingChildrenAmount(childrenCredit);
        w4.setDependentsTotal(childrenCredit);
        w4.setSignedDate(LocalDate.now().minusMonths(5).toString());
        return w4;
    }

    private WorkWeek week(Company company, LocalDate monday) {
        WorkWeek week = new WorkWeek();
        week.setCompany(company);
        week.setStartDate(monday);
        week.setEndDate(monday.plusDays(6));
        return workWeekRepository.save(week);
    }

    /** Monday to Friday, clocking in at 13:00 UTC (8 or 9 a.m. in Miami). */
    private void logWeek(User worker, WorkWeek week, int hoursPerDay, TimesheetStatus status) {
        for (int day = 0; day < 5; day++) {
            LocalDateTime clockIn = week.getStartDate().plusDays(day).atTime(13, 0);
            timeLogRepository.save(log(worker, week, EventType.INGRESO, clockIn));
            timeLogRepository.save(log(worker, week, EventType.SALIDA, clockIn.plusHours(hoursPerDay)));
        }
        WeeklyTimesheet timesheet = new WeeklyTimesheet();
        timesheet.setUser(worker);
        timesheet.setWorkWeek(week);
        timesheet.setStatus(status);
        timesheet.setSubmittedAt(week.getEndDate().plusDays(1).atTime(14, 0));
        if (status == TimesheetStatus.APPROVED) {
            timesheet.setApprovedAt(week.getEndDate().plusDays(2).atTime(15, 0));
        }
        timesheetRepository.save(timesheet);
    }

    private TimeLog log(User worker, WorkWeek week, EventType type, LocalDateTime timestamp) {
        TimeLog log = new TimeLog();
        log.setUser(worker);
        log.setWorkWeek(week);
        log.setEventType(type);
        log.setTimestamp(timestamp);
        return log;
    }
}
