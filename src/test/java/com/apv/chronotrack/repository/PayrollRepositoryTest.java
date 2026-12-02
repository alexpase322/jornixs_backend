package com.apv.chronotrack.repository;

import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.PayFrequency;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.PayrollRun;
import com.apv.chronotrack.models.Role;
import com.apv.chronotrack.models.RoleName;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.models.WorkWeek;
import com.apv.chronotrack.models.WorkerType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Boots the real JPA mappings against an in-memory database. It proves that the new
 * columns and tables can be created and that every payroll query is valid, which is
 * what would otherwise only fail when the application starts in production.
 */
@DataJpaTest
@TestPropertySource(properties = {
        "DB_URL=jdbc:h2:mem:payroll",
        "DB_USERNAME=sa",
        "DB_PASSWORD=",
        "SCHEMA=PUBLIC",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jpa.show-sql=false"
})
class PayrollRepositoryTest {

    @Autowired
    private TestEntityManager em;
    @Autowired
    private UserRepository userRepository;
    @Autowired
    private WorkWeekRepository workWeekRepository;
    @Autowired
    private PayrollRunRepository runRepository;
    @Autowired
    private PayStubRepository stubRepository;

    private Company company;
    private User employee;

    @BeforeEach
    void setUp() {
        company = new Company();
        company.setCompanyName("Test Co");
        company.setEin("12-3456789");
        company.setPayFrequency(PayFrequency.BIWEEKLY);
        company.setStateCode("FL");
        company.setSutaRate(new BigDecimal("2.7"));
        company.setSutaWageBase(new BigDecimal("7000"));
        em.persist(company);

        Role role = new Role();
        role.setRoleName(RoleName.ROLE_TRABAJADOR);
        em.persist(role);

        employee = new User();
        employee.setEmail("employee@example.com");
        employee.setPasswordHash("x");
        employee.setFullName("Erin Employee");
        employee.setHourlyRate(new BigDecimal("20.00"));
        employee.setRole(role);
        employee.setCompany(company);
        employee.setWorkerType(WorkerType.EMPLOYEE_W2);
        employee.setW4Data("{\"firstName\":\"Erin\"}");
        employee.setHireDate(LocalDate.of(2026, 1, 5));
        em.persist(employee);
    }

    @Test
    @DisplayName("Users created before W-2 support (no worker type) count as 1099 contractors")
    void legacyUsersDefaultToContractor() {
        User legacy = new User();
        legacy.setEmail("legacy@example.com");
        legacy.setPasswordHash("x");
        legacy.setRole(employee.getRole());
        legacy.setCompany(company);
        em.persistAndFlush(legacy);
        em.clear();

        User reloaded = userRepository.findByEmail("legacy@example.com").orElseThrow();
        assertNull(reloaded.getWorkerType());
        assertEquals(WorkerType.CONTRACTOR_1099, reloaded.getEffectiveWorkerType());
        assertTrue(userRepository.findByEmail("employee@example.com").orElseThrow().isW2Employee());
    }

    @Test
    @DisplayName("Work weeks are selected by the date they end")
    void workWeeksEndingInPeriod() {
        persistWeek(LocalDate.of(2026, 3, 30));
        WorkWeek second = persistWeek(LocalDate.of(2026, 4, 6));
        persistWeek(LocalDate.of(2026, 4, 13));
        em.flush();

        List<WorkWeek> weeks = workWeekRepository.findByCompanyAndEndDateBetweenOrderByStartDateAsc(
                company, LocalDate.of(2026, 4, 6), LocalDate.of(2026, 4, 12));
        assertEquals(1, weeks.size());
        assertEquals(second.getId(), weeks.get(0).getId());
    }

    @Test
    @DisplayName("Payroll runs and pay stubs are stored and found by period, year and employee")
    void payrollRunsAndStubs() {
        PayrollRun april = persistRun(LocalDate.of(2026, 4, 6), LocalDate.of(2026, 4, 12), LocalDate.of(2026, 4, 17), "950.00");
        PayrollRun may = persistRun(LocalDate.of(2026, 5, 4), LocalDate.of(2026, 5, 10), LocalDate.of(2026, 5, 15), "800.00");
        em.flush();
        em.clear();

        assertEquals(List.of(may.getId(), april.getId()),
                runRepository.findByCompanyOrderByPayDateDescIdDesc(company).stream().map(PayrollRun::getId).toList());
        assertEquals(may.getId(), runRepository.findTopByCompanyOrderByPayDateDescIdDesc(company).orElseThrow().getId());

        assertEquals(1, runRepository.countOverlapping(company, LocalDate.of(2026, 4, 12), LocalDate.of(2026, 4, 18)));
        assertEquals(0, runRepository.countOverlapping(company, LocalDate.of(2026, 4, 13), LocalDate.of(2026, 4, 19)));

        assertEquals(2, stubRepository.findByUserAndTaxYear(employee, 2026).size());
        assertEquals(0, stubRepository.findByUserAndTaxYear(employee, 2027).size());
        assertEquals(2, stubRepository.findByUserOrderByPayDateDescIdDesc(employee).size());
        assertEquals(2, stubRepository.findByCompanyAndTaxYear(company, 2026).size());

        List<PayStub> secondQuarter = stubRepository.findByCompanyAndPayDateBetween(
                company, LocalDate.of(2026, 5, 1), LocalDate.of(2026, 5, 31));
        assertEquals(1, secondQuarter.size());
        assertEquals(0, new BigDecimal("800.00").compareTo(secondQuarter.get(0).getGrossPay()));
        assertEquals("Erin Employee", secondQuarter.get(0).getEmployeeName());

        // Deleting a run removes its pay stubs with it
        runRepository.delete(runRepository.findById(may.getId()).orElseThrow());
        em.flush();
        assertEquals(1, stubRepository.findByUserAndTaxYear(employee, 2026).size());
    }

    private WorkWeek persistWeek(LocalDate monday) {
        WorkWeek week = new WorkWeek();
        week.setCompany(company);
        week.setStartDate(monday);
        week.setEndDate(monday.plusDays(6));
        return em.persist(week);
    }

    private PayrollRun persistRun(LocalDate start, LocalDate end, LocalDate payDate, String gross) {
        PayrollRun run = new PayrollRun();
        run.setCompany(company);
        run.setPeriodStart(start);
        run.setPeriodEnd(end);
        run.setPayDate(payDate);
        run.setPayFrequency(PayFrequency.WEEKLY);

        PayStub stub = new PayStub();
        stub.setRun(run);
        stub.setUser(employee);
        stub.setPayDate(payDate);
        stub.setTaxYear(payDate.getYear());
        stub.setEmployeeName(employee.getFullName());
        stub.setHourlyRate(employee.getHourlyRate());
        stub.setGrossPay(new BigDecimal(gross));
        stub.setNetPay(new BigDecimal(gross));
        run.getStubs().add(stub);
        return runRepository.save(run);
    }
}
