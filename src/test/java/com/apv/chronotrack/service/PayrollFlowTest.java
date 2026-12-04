package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.Form940Dto;
import com.apv.chronotrack.DTO.Form941Dto;
import com.apv.chronotrack.DTO.Nec1099Dto;
import com.apv.chronotrack.DTO.Nec1099PdfRequest;
import com.apv.chronotrack.DTO.Nec1099ReportDto;
import com.apv.chronotrack.DTO.PayStubDto;
import com.apv.chronotrack.DTO.PayrollRunDto;
import com.apv.chronotrack.DTO.PayrollRunRequest;
import com.apv.chronotrack.DTO.W2Dto;
import com.apv.chronotrack.DTO.W2ReportDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.DTO.W9Data;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.EventType;
import com.apv.chronotrack.models.FilingStatus;
import com.apv.chronotrack.models.LunchPolicy;
import com.apv.chronotrack.models.AdjustmentType;
import com.apv.chronotrack.models.PayAdjustment;
import com.apv.chronotrack.models.PayFrequency;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.PayrollRun;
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
import com.apv.chronotrack.repository.LunchPolicyRepository;
import com.apv.chronotrack.repository.PayAdjustmentRepository;
import com.apv.chronotrack.repository.PayStubRepository;
import com.apv.chronotrack.repository.PayrollRunRepository;
import com.apv.chronotrack.repository.TimeLogRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.apv.chronotrack.repository.UserWorkAssignmentRepository;
import com.apv.chronotrack.repository.WeeklyTimesheetRepository;
import com.apv.chronotrack.repository.WorkLocationRepository;
import com.apv.chronotrack.repository.WorkWeekRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.lowagie.text.pdf.PdfReader;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Runs one payroll from clock-in records to pay stubs and tax forms, with the database
 * replaced by mocks. The PDFs it produces are written to target/payroll-samples so they
 * can be opened and checked by eye.
 */
class PayrollFlowTest {

    private static final Path SAMPLES = Path.of("target", "payroll-samples");

    private final UserRepository userRepository = mock(UserRepository.class);
    private final CompanyRepository companyRepository = mock(CompanyRepository.class);
    private final WorkWeekRepository workWeekRepository = mock(WorkWeekRepository.class);
    private final TimeLogRepository timeLogRepository = mock(TimeLogRepository.class);
    private final WeeklyTimesheetRepository timesheetRepository = mock(WeeklyTimesheetRepository.class);
    private final PayrollRunRepository runRepository = mock(PayrollRunRepository.class);
    private final PayStubRepository stubRepository = mock(PayStubRepository.class);
    private final AuditService auditService = mock(AuditService.class);
    private final LunchPolicyRepository lunchPolicyRepository = mock(LunchPolicyRepository.class);
    private final UserWorkAssignmentRepository assignmentRepository = mock(UserWorkAssignmentRepository.class);
    private final WorkLocationRepository workLocationRepository = mock(WorkLocationRepository.class);
    private final PayAdjustmentRepository adjustmentRepository = mock(PayAdjustmentRepository.class);
    private final TimeAlertService alertService = mock(TimeAlertService.class);
    private final ObjectMapper objectMapper = new ObjectMapper();

    private W4Service w4Service;
    private PayrollService payrollService;
    private PayrollFormsService formsService;
    private PayrollPdfService pdfService;
    private PayrollCalculationService hoursService;
    private Form1099Service form1099Service;
    private Form1099PdfService form1099PdfService;

    private Company company;
    private User admin;
    private User maria;
    private User carlos;
    private User contractor;
    private WorkWeek week;
    private final List<PayStub> savedStubs = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        w4Service = new W4Service(userRepository, objectMapper, auditService);
        hoursService = new PayrollCalculationService(timesheetRepository, lunchPolicyRepository);
        payrollService = new PayrollService(userRepository, companyRepository, workWeekRepository, timeLogRepository,
                runRepository, stubRepository, hoursService, w4Service, auditService,
                assignmentRepository, workLocationRepository, alertService);
        form1099Service = new Form1099Service(userRepository, workWeekRepository, timeLogRepository, hoursService, objectMapper, adjustmentRepository);
        form1099PdfService = new Form1099PdfService(form1099Service);
        formsService = new PayrollFormsService(userRepository, stubRepository, w4Service);
        pdfService = new PayrollPdfService(userRepository, stubRepository, payrollService, formsService, w4Service);

        company = new Company();
        company.setId(1L);
        company.setCompanyName("Demo Cleaning Co LLC");
        company.setAddress("100 Example Ave, Suite 300, Miami, FL 33131, USA");
        company.setPhoneNumber("(305) 555-0100");
        company.setEin("12-3456789");
        company.setPayFrequency(PayFrequency.WEEKLY);
        company.setStateCode("FL");
        company.setSutaRate(new BigDecimal("2.7"));
        company.setSutaWageBase(new BigDecimal("7000"));

        admin = user(10L, "Ana Admin", RoleName.ROLE_ADMINISTRADOR, null, "0");
        maria = user(11L, "Maria L. Gomez", RoleName.ROLE_TRABAJADOR, WorkerType.EMPLOYEE_W2, "20.00");
        carlos = user(12L, "Carlos Perez", RoleName.ROLE_TRABAJADOR, WorkerType.EMPLOYEE_W2, "30.00");
        contractor = user(13L, "Pedro Contractor", RoleName.ROLE_TRABAJADOR, WorkerType.CONTRACTOR_1099, "25.00");

        W4Data mariaW4 = w4("Maria", "L", "Gomez", "78 SW 7th St Apt 4", "Miami, FL 33130", "123-45-6789", FilingStatus.SINGLE_OR_MFS);
        maria.setW4Data(objectMapper.writeValueAsString(mariaW4));
        maria.setHireDate(LocalDate.of(2026, 3, 2));
        W4Data carlosW4 = w4("Carlos", null, "Perez", "910 Coral Way", "Miami, FL 33145", "234-56-7890", FilingStatus.MARRIED_JOINTLY);
        carlosW4.setQualifyingChildrenAmount(new BigDecimal("4400"));
        carlosW4.setDependentsTotal(new BigDecimal("4400"));
        carlos.setW4Data(objectMapper.writeValueAsString(carlosW4));

        week = new WorkWeek();
        week.setId(100L);
        week.setCompany(company);
        week.setStartDate(LocalDate.of(2026, 4, 6));
        week.setEndDate(LocalDate.of(2026, 4, 12));

        for (User u : List.of(admin, maria, carlos, contractor)) {
            when(userRepository.findById(u.getId())).thenReturn(Optional.of(u));
        }
        when(userRepository.findByCompany(company)).thenReturn(List.of(admin, maria, carlos, contractor));
        when(workWeekRepository.findByCompanyAndEndDateBetweenOrderByStartDateAsc(eq(company), any(), any())).thenReturn(List.of(week));
        // Maria: 5 days x 9 hours = 45 hours (5 overtime). Carlos: 5 days x 8 hours = 40 hours.
        when(timeLogRepository.findByUserAndWorkWeekOrderByTimestampAsc(maria, week)).thenReturn(weekLogs(maria, 9));
        when(timeLogRepository.findByUserAndWorkWeekOrderByTimestampAsc(carlos, week)).thenReturn(weekLogs(carlos, 8));
        when(timeLogRepository.findByUserAndWorkWeekOrderByTimestampAsc(contractor, week)).thenReturn(weekLogs(contractor, 8));
        when(timesheetRepository.findByUserAndWorkWeek(any(), any())).thenReturn(Optional.empty());
        when(runRepository.findTopByCompanyOrderByPayDateDescIdDesc(company)).thenReturn(Optional.empty());
        when(stubRepository.findByUserAndTaxYear(any(), anyInt())).thenReturn(List.of());
        when(runRepository.save(any(PayrollRun.class))).thenAnswer(invocation -> {
            PayrollRun run = invocation.getArgument(0);
            run.setId(500L);
            long id = 900L;
            for (PayStub stub : run.getStubs()) {
                stub.setId(id++);
                savedStubs.add(stub);
            }
            return run;
        });
        Files.createDirectories(SAMPLES);
    }

    @Test
    @DisplayName("Preview pays only W-2 employees and calculates every tax")
    void previewCalculatesPayAndTaxes() {
        PayrollRunDto preview = payrollService.preview(admin, request());

        assertFalse(preview.isFinalized());
        assertNull(preview.getId());
        assertEquals(2, preview.getEmployeeCount(), "the 1099 contractor must not be in a W-2 payroll");

        PayStubDto carlosStub = preview.getStubs().get(0);
        PayStubDto mariaStub = preview.getStubs().get(1);
        assertEquals("Maria L. Gomez", mariaStub.getEmployeeName());

        // Maria: 40 h x $20 + 5 h x $30 = $950
        assertMoney("40.00", mariaStub.getRegularHours());
        assertMoney("5.00", mariaStub.getOvertimeHours());
        assertMoney("800.00", mariaStub.getRegularPay());
        assertMoney("150.00", mariaStub.getOvertimePay());
        assertMoney("950.00", mariaStub.getGrossPay());
        // Single, weekly: 49,400 - 8,600 = 40,800 -> 1,240 + 12% x 20,900 = 3,748 -> / 52 = 72.08
        assertMoney("72.08", mariaStub.getFederalIncomeTax());
        assertMoney("58.90", mariaStub.getSocialSecurityTax());
        assertMoney("13.78", mariaStub.getMedicareTax());
        assertMoney("805.24", mariaStub.getNetPay());
        assertMoney("5.70", mariaStub.getFutaTax());
        assertMoney("25.65", mariaStub.getSutaTax());

        // Carlos: 40 h x $30 = $1,200; married jointly with a $4,400 credit -> no income tax withheld
        assertMoney("1200.00", carlosStub.getGrossPay());
        assertMoney("0.00", carlosStub.getFederalIncomeTax());
        assertMoney("74.40", carlosStub.getSocialSecurityTax());
        assertMoney("17.40", carlosStub.getMedicareTax());
        assertMoney("1108.20", carlosStub.getNetPay());

        assertMoney("2150.00", preview.getTotalGross());
        assertMoney("1913.44", preview.getTotalNet());
        // 72.08 FIT + 2 x (133.30 SS + 31.18 Medicare)
        assertMoney("401.04", preview.getTotalFederalDeposit());
        assertTrue(preview.getWarnings().stream().anyMatch(w -> w.contains("not approved")),
                "open timesheets must be flagged before paying");
    }

    @Test
    @DisplayName("Bonus is taxed, after-tax deduction lowers net pay only")
    void adjustments() {
        PayrollRunRequest request = request();
        PayrollRunRequest.Adjustment adjustment = new PayrollRunRequest.Adjustment();
        adjustment.setWorkerId(carlos.getId());
        adjustment.setOtherEarnings(new BigDecimal("100"));
        adjustment.setOtherEarningsDescription("Bonus");
        adjustment.setOtherDeductions(new BigDecimal("50"));
        adjustment.setOtherDeductionsDescription("Uniform");
        request.setAdjustments(List.of(adjustment));

        PayStubDto stub = payrollService.preview(admin, request).getStubs().get(0);
        assertMoney("1300.00", stub.getGrossPay());
        assertMoney("80.60", stub.getSocialSecurityTax());
        assertMoney("18.85", stub.getMedicareTax());
        // 67,600 - 12,900 = 54,700 -> 2,480 + 12% x 10,600 = 3,752 / 52 = 72.15 - 84.62 credit -> 0
        assertMoney("0.00", stub.getFederalIncomeTax());
        assertMoney("1150.55", stub.getNetPay());
    }

    @Test
    @DisplayName("A period in which everyone was already paid is rejected")
    void overlappingPeriodIsRejected() {
        when(stubRepository.findPaidWorkerIds(any(), any(), any())).thenReturn(List.of(maria.getId(), carlos.getId()));
        assertThrows(BusinessRuleException.class, () -> payrollService.preview(admin, request()));
    }

    @Test
    @DisplayName("Payroll can be run workplace by workplace and nobody is paid twice")
    void payrollByWorkplace() {
        WorkLocation north = workplace(1L, "North site");
        WorkLocation south = workplace(2L, "South site");
        when(assignmentRepository.findByCompanyWithLocation(company))
                .thenReturn(List.of(assignment(maria, north), assignment(carlos, south)));
        when(workLocationRepository.findById(1L)).thenReturn(Optional.of(north));

        PayrollRunRequest northOnly = request();
        northOnly.setWorkLocationId(1L);
        PayrollRunDto northRun = payrollService.preview(admin, northOnly);
        assertEquals(1, northRun.getEmployeeCount());
        assertEquals("Maria L. Gomez", northRun.getStubs().get(0).getEmployeeName());
        assertEquals("North site", northRun.getStubs().get(0).getWorkLocationName());
        assertEquals("North site", northRun.getWorkLocationName());
        assertMoney("950.00", northRun.getTotalGross());

        // Once the north site is paid, a run for every workplace pays only who is left
        when(stubRepository.findPaidWorkerIds(any(), any(), any())).thenReturn(List.of(maria.getId()));
        PayrollRunDto rest = payrollService.preview(admin, request());
        assertEquals(1, rest.getEmployeeCount());
        assertEquals("Carlos Perez", rest.getStubs().get(0).getEmployeeName());
        assertEquals("South site", rest.getStubs().get(0).getWorkLocationName());
        assertTrue(rest.getWarnings().stream().anyMatch(w -> w.contains("Already paid") && w.contains("Maria")));
    }

    @Test
    @DisplayName("The company lunch rule lowers the hours that are paid")
    void lunchRuleLowersPaidHours() {
        LunchPolicy policy = new LunchPolicy();
        policy.setCompany(company);
        policy.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        policy.setLunchMinutes(30);
        policy.setMinShiftMinutes(360);
        when(lunchPolicyRepository.findByCompanyOrderByEffectiveFromAscIdAsc(company)).thenReturn(List.of(policy));

        PayrollRunDto preview = payrollService.preview(admin, request());
        PayStubDto carlosStub = preview.getStubs().get(0);
        PayStubDto mariaStub = preview.getStubs().get(1);
        // Maria: 5 days x (9 h - 30 min) = 42.5 h -> 40 regular + 2.5 overtime
        assertMoney("40.00", mariaStub.getRegularHours());
        assertMoney("2.50", mariaStub.getOvertimeHours());
        assertMoney("875.00", mariaStub.getGrossPay());
        // Carlos: 5 days x (8 h - 30 min) = 37.5 h
        assertMoney("37.50", carlosStub.getRegularHours());
        assertMoney("1125.00", carlosStub.getGrossPay());
    }

    @Test
    @DisplayName("Form 1099-NEC takes approved timesheets and prints the amount the administrator confirms")
    void form1099Nec() throws Exception {
        contractor.setW9Data(objectMapper.writeValueAsString(
                new W9Data(null, "Individual/sole proprietor", null, null, "455 NW 2nd Ave", "Miami, FL 33128", "345-67-8901", null)));
        when(timeLogRepository.findByWorkWeeks(any())).thenReturn(weekLogs(contractor, 8));
        WeeklyTimesheet approved = new WeeklyTimesheet();
        approved.setStatus(TimesheetStatus.APPROVED);
        when(timesheetRepository.findByUserAndWorkWeek(contractor, week)).thenReturn(Optional.of(approved));

        Nec1099ReportDto report = form1099Service.report(admin, 2026);
        assertMoney("2000", report.getThreshold());
        assertTrue(report.isOfficialFormAvailable());
        assertEquals(1, report.getContractors().size(), "W-2 employees do not get a 1099-NEC");
        Nec1099Dto pedro = report.getContractors().get(0);
        assertEquals("Pedro Contractor", pedro.getRecipientName());
        // 40 approved hours x $25
        assertMoney("1000.00", pedro.getTimesheetCompensation());
        assertEquals(1, pedro.getApprovedWeeks());
        assertEquals("8901", pedro.getTinLast4());
        assertEquals("SSN", pedro.getTinType());
        assertFalse(pedro.isReportable(), "$1,000 is below the $2,000 threshold for 2026");

        // Other income entered for the contractor counts toward the form; a deduction does not lower it
        when(adjustmentRepository.findByCompanyAndDateBetween(eq(company), any(), any()))
                .thenReturn(List.of(adjustment(AdjustmentType.EARNING, "Tips", "1200.00"), adjustment(AdjustmentType.DEDUCTION, "Advance", "300.00")));
        Nec1099Dto withTips = form1099Service.report(admin, 2026).getContractors().get(0);
        assertMoney("1200.00", withTips.getOtherIncome());
        assertMoney("2200.00", withTips.getProposedCompensation());
        assertTrue(withTips.isReportable());
        when(adjustmentRepository.findByCompanyAndDateBetween(eq(company), any(), any())).thenReturn(List.of());

        Nec1099PdfRequest request = new Nec1099PdfRequest();
        request.setYear(2026);
        // Printing every contractor skips the ones below the threshold
        assertThrows(BusinessRuleException.class, () -> form1099PdfService.necPdf(admin, request));

        // The administrator confirms what was actually paid for the year
        Nec1099PdfRequest.Amount amount = new Nec1099PdfRequest.Amount();
        amount.setWorkerId(contractor.getId());
        amount.setNonemployeeCompensation(new BigDecimal("26480.00"));
        request.setAmounts(List.of(amount));
        request.setWorkerId(contractor.getId());
        // Copy B, instructions for the recipient, Copy 2
        assertEquals(3, write("form-1099-nec-2026.pdf", form1099PdfService.necPdf(admin, request)));

        Nec1099ReportDto earlier = form1099Service.report(admin, 2025);
        assertMoney("600", earlier.getThreshold());
        assertFalse(earlier.isOfficialFormAvailable(), "only the revision for 2026 and later is bundled");
    }

    @Test
    @DisplayName("Finalized payroll feeds Forms 941, 940 and W-2, and every PDF is produced")
    void formsAndPdfs() throws IOException {
        PayrollRunDto run = payrollService.finalizeRun(admin, request());
        assertTrue(run.isFinalized());
        assertEquals(500L, run.getId());

        PayrollRun savedRun = savedStubs.get(0).getRun();
        when(runRepository.findById(500L)).thenReturn(Optional.of(savedRun));
        when(runRepository.findTopByCompanyOrderByPayDateDescIdDesc(company)).thenReturn(Optional.of(savedRun));
        when(stubRepository.findByCompanyAndPayDateBetween(eq(company), any(), any())).thenReturn(savedStubs);
        when(stubRepository.findByCompanyAndTaxYear(company, 2026)).thenReturn(savedStubs);
        for (PayStub stub : savedStubs) {
            when(stubRepository.findById(stub.getId())).thenReturn(Optional.of(stub));
            when(stubRepository.findByUserAndTaxYear(stub.getUser(), 2026)).thenReturn(List.of(stub));
        }

        // ---- Form 941, second quarter of 2026 ----
        Form941Dto f941 = formsService.form941(admin, 2026, 2, new BigDecimal("401.04"));
        assertMoney("2150.00", f941.getLine2Wages());
        assertMoney("72.08", f941.getLine3FederalIncomeTax());
        assertMoney("266.60", f941.getLine5aTax());
        assertMoney("62.35", f941.getLine5cTax());
        assertMoney("328.95", f941.getLine5eTotal());
        assertMoney("401.03", f941.getLine6TotalBeforeAdjustments());
        assertMoney("0.01", f941.getLine7FractionsOfCents());
        assertMoney("401.04", f941.getLine12TotalTaxes());
        assertMoney("401.04", f941.getMonth1Liability());
        assertTrue(f941.isUnder2500());
        assertNull(f941.getLine14BalanceDue(), "deposits equal the tax, so nothing is due");

        // ---- Form 940, 2026 ----
        Form940Dto f940 = formsService.form940(admin, 2026, null);
        assertMoney("2150.00", f940.getLine3TotalPayments());
        assertMoney("2150.00", f940.getLine7TaxableFutaWages());
        assertMoney("12.90", f940.getLine8FutaTax());
        assertFalse(f940.isQuarterlyBreakdownRequired());

        // ---- Form W-2, 2026 ----
        W2ReportDto w2 = formsService.w2Report(admin, 2026);
        assertEquals(2, w2.getEmployees().size());
        W2Dto mariaW2 = w2.getEmployees().get(1);
        assertEquals("6789", mariaW2.getSsnLast4());
        assertMoney("950.00", mariaW2.getBox1Wages());
        assertMoney("72.08", mariaW2.getBox2FederalIncomeTax());
        assertMoney("58.90", mariaW2.getBox4SocialSecurityTax());
        // Only the "half" of time-and-a-half: 5 h x $10
        assertMoney("50.00", mariaW2.getBox12QualifiedOvertime());
        assertMoney("2150.00", w2.getTotals().getBox1Wages());

        // ---- PDFs ----
        assertEquals(2, write("pay-stubs.pdf", pdfService.runPayStubsPdf(admin, 500L)));
        assertEquals(1, write("pay-stub-maria.pdf", pdfService.payStubPdf(maria, savedStubs.get(1).getId())));
        assertEquals(3, write("form-941.pdf", pdfService.form941Pdf(admin, 2026, 2, new BigDecimal("401.04"))));
        assertEquals(3, write("form-940.pdf", pdfService.form940Pdf(admin, 2026, null)));
        assertEquals(10, write("forms-w2.pdf", pdfService.w2Pdf(admin, 2026, null)), "5 pages per employee");
        assertEquals(5, write("form-w2-maria.pdf", pdfService.w2Pdf(admin, 2026, maria.getId())));
        assertEquals(1, write("w3-totals.pdf", pdfService.w3TotalsPdf(admin, 2026)));
        assertEquals(5, write("form-w4-maria.pdf", pdfService.w4PdfForWorker(maria.getId(), admin)));
        assertEquals(5, write("form-w4-carlos.pdf", pdfService.ownW4Pdf(carlos)));
    }

    @Test
    @DisplayName("A worker cannot open another worker's pay stub")
    void payStubAccess() {
        payrollService.finalizeRun(admin, request());
        PayStub mariaStub = savedStubs.get(1);
        when(stubRepository.findById(mariaStub.getId())).thenReturn(Optional.of(mariaStub));

        assertEquals(mariaStub, payrollService.stubFor(maria, mariaStub.getId()));
        assertEquals(mariaStub, payrollService.stubFor(admin, mariaStub.getId()));
        assertThrows(com.apv.chronotrack.exception.UnauthorizedException.class,
                () -> payrollService.stubFor(carlos, mariaStub.getId()));
    }

    // ------------------------------------------------------------------ helpers

    private PayrollRunRequest request() {
        PayrollRunRequest request = new PayrollRunRequest();
        request.setPeriodStart(LocalDate.of(2026, 4, 6));
        request.setPeriodEnd(LocalDate.of(2026, 4, 12));
        request.setPayDate(LocalDate.of(2026, 4, 17));
        return request;
    }

    private User user(Long id, String name, RoleName roleName, WorkerType type, String hourlyRate) {
        Role role = new Role();
        role.setRoleName(roleName);
        User user = new User();
        user.setId(id);
        user.setFullName(name);
        user.setEmail(name.toLowerCase().replace(' ', '.') + "@example.com");
        user.setRole(role);
        user.setCompany(company);
        user.setWorkerType(type);
        user.setHourlyRate(new BigDecimal(hourlyRate));
        return user;
    }

    private static W4Data w4(String first, String initial, String last, String street, String cityStateZip, String ssn, FilingStatus status) {
        W4Data w4 = new W4Data();
        w4.setFirstName(first);
        w4.setMiddleInitial(initial);
        w4.setLastName(last);
        w4.setStreetAddress(street);
        w4.setCityStateZip(cityStateZip);
        w4.setSsn(ssn);
        w4.setFilingStatus(status);
        w4.setSignedDate("2026-03-02");
        return w4;
    }

    private PayAdjustment adjustment(AdjustmentType type, String description, String amount) {
        PayAdjustment adjustment = new PayAdjustment();
        adjustment.setCompany(company);
        adjustment.setUser(contractor);
        adjustment.setDate(LocalDate.of(2026, 4, 10));
        adjustment.setType(type);
        adjustment.setDescription(description);
        adjustment.setAmount(new BigDecimal(amount));
        return adjustment;
    }

    private WorkLocation workplace(Long id, String name) {
        WorkLocation location = new WorkLocation();
        location.setId(id);
        location.setName(name);
        location.setCompany(company);
        return location;
    }

    private static UserWorkLocationAssignment assignment(User user, WorkLocation location) {
        UserWorkLocationAssignment assignment = new UserWorkLocationAssignment();
        assignment.setUser(user);
        assignment.setWorkLocation(location);
        assignment.setCurrent(true);
        assignment.setAssignmentDate(LocalDateTime.of(2026, 1, 5, 9, 0));
        return assignment;
    }

    private List<TimeLog> weekLogs(User user, int hoursPerDay) {
        List<TimeLog> logs = new ArrayList<>();
        for (int day = 0; day < 5; day++) {
            LocalDateTime start = LocalDateTime.of(2026, 4, 6 + day, 8, 0);
            logs.add(log(user, EventType.INGRESO, start));
            logs.add(log(user, EventType.SALIDA, start.plusHours(hoursPerDay)));
        }
        return logs;
    }

    private TimeLog log(User user, EventType type, LocalDateTime timestamp) {
        TimeLog log = new TimeLog();
        log.setUser(user);
        log.setEventType(type);
        log.setTimestamp(timestamp);
        log.setWorkWeek(week);
        return log;
    }

    private static void assertMoney(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    /** Saves the PDF for visual review and returns its page count. */
    private static int write(String name, byte[] pdf) throws IOException {
        Files.write(SAMPLES.resolve(name), pdf);
        PdfReader reader = new PdfReader(pdf);
        int pages = reader.getNumberOfPages();
        reader.close();
        return pages;
    }
}
