package com.apv.chronotrack.service;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.TimeLog;
import com.apv.chronotrack.models.TimesheetStatus;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.UserWorkLocationAssignment;
import com.apv.chronotrack.models.WeeklyTimesheet;
import com.apv.chronotrack.models.WorkLocation;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.models.WorkerType;
import com.apv.chronotrack.repository.CompanyRepository;
import com.apv.chronotrack.repository.RoleRepository;
import com.apv.chronotrack.repository.TimeAlertRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** The real time services on an in-memory database, with a clock the tests move. */
@DataJpaTest
@TestPropertySource(properties = {
        "DB_URL=jdbc:h2:mem:time",
        "DB_USERNAME=sa",
        "DB_PASSWORD=",
        "SCHEMA=PUBLIC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.show-sql=false"
})
@Import({WorkWeekService.class, ShiftLookup.class, TimeAlertService.class, PunchService.class, TimeCorrectionService.class,
        TimeLogService.class, TimesheetService.class, AdminService.class, PayrollCalculationService.class,
        PayAdjustmentService.class, Form1099Service.class, PayrollService.class, W4Service.class,
        TimeTestSupport.Beans.class})
abstract class TimeTestSupport {

    static final String NEW_YORK = "America/New_York";

    static class TestClock extends Clock {
        private Instant now = Instant.parse("2026-11-01T12:00:00Z");

        void set(LocalDateTime utc) {
            now = utc.toInstant(ZoneOffset.UTC);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @TestConfiguration
    static class Beans {
        @Bean
        TestClock clock() {
            return new TestClock();
        }

        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    @MockitoBean EmailService emailService;
    @MockitoBean AuditService auditService;

    @Autowired TestClock clock;
    @Autowired EntityManager em;
    @Autowired CompanyRepository companyRepository;
    @Autowired RoleRepository roleRepository;
    @Autowired UserRepository userRepository;
    @Autowired TimeLogRepository timeLogRepository;
    @Autowired TimeAlertRepository alertRepository;
    @Autowired WorkWeekRepository workWeekRepository;
    @Autowired WeeklyTimesheetRepository timesheetRepository;
    @Autowired WorkLocationRepository workLocationRepository;
    @Autowired UserWorkAssignmentRepository assignmentRepository;
    @Autowired WorkWeekService workWeekService;
    @Autowired ShiftLookup shiftLookup;
    @Autowired TimeAlertService alertService;
    @Autowired PunchService punchService;
    @Autowired TimeCorrectionService correctionService;
    @Autowired TimeLogService timeLogService;
    @Autowired TimesheetService timesheetService;
    @Autowired AdminService adminService;
    @Autowired Form1099Service form1099Service;
    @Autowired PayrollService payrollService;

    Company company;
    User admin;
    User worker;
    WorkLocation north;
    WorkLocation south;

    void createCompany(String timeZone) {
        company = new Company();
        company.setCompanyName("Test Co");
        company.setTimeZone(timeZone);
        company.setTimeZoneSince(timeZone != null ? at("2026-10-01T00:00") : null);
        company = companyRepository.save(company);
        admin = createUser("admin@example.com", RoleName.ROLE_ADMINISTRADOR, null);
        worker = createUser("worker@example.com", RoleName.ROLE_TRABAJADOR, WorkerType.CONTRACTOR_1099);
        north = createWorkplace("North site");
        south = createWorkplace("South site");
        assign(worker, north);
    }

    User createUser(String email, RoleName roleName, WorkerType type) {
        Role role = roleRepository.findByRoleName(roleName).orElseGet(() -> {
            Role created = new Role();
            created.setRoleName(roleName);
            return roleRepository.save(created);
        });
        User user = new User();
        user.setEmail(email);
        user.setFullName(email.substring(0, email.indexOf('@')));
        user.setPasswordHash("x");
        user.setHourlyRate(new BigDecimal("20.00"));
        user.setRole(role);
        user.setCompany(company);
        user.setWorkerType(type);
        return userRepository.save(user);
    }

    WorkLocation createWorkplace(String name) {
        WorkLocation location = new WorkLocation();
        location.setCompany(company);
        location.setName(name);
        location.setLatitude(25.0);
        location.setLongitude(-80.0);
        location.setGeofenceRadiusMeters(150.0);
        return workLocationRepository.save(location);
    }

    void assign(User user, WorkLocation location) {
        UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
        assignment.setUser(user);
        assignment.setWorkLocation(location);
        assignment.setCurrent(true);
        assignmentRepository.save(assignment);
    }

    /** A row as older versions wrote it: no source, week given by hand. */
    TimeLog legacyLog(User user, EventType type, String utc, LocalDate monday) {
        TimeLog log = new TimeLog();
        log.setUser(user);
        log.setEventType(type);
        log.setTimestamp(at(utc));
        log.setWorkWeek(workWeekService.findOrCreateWeek(company, monday));
        return timeLogRepository.save(log);
    }

    void setStatus(User user, LocalDate monday, TimesheetStatus status) {
        WeeklyTimesheet timesheet = workWeekService.findOrCreateTimesheet(user, workWeekService.findOrCreateWeek(company, monday));
        timesheet.setStatus(status);
        timesheetRepository.save(timesheet);
    }

    WorkWeek weekOf(LocalDate monday) {
        return workWeekRepository.findFirstByCompanyAndStartDateAndEndDateOrderByIdAsc(company, monday, monday.plusDays(6)).orElseThrow();
    }

    void now(String utc) {
        clock.set(at(utc));
    }

    static LocalDateTime at(String utc) {
        return LocalDateTime.parse(utc);
    }

    static LocalDate day(String date) {
        return LocalDate.parse(date);
    }
}
