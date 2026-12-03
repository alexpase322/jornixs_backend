package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.Form940Dto;
import com.apv.chronotrack.DTO.Form941Dto;
import com.apv.chronotrack.DTO.W2Dto;
import com.apv.chronotrack.DTO.W2ReportDto;
import com.apv.chronotrack.DTO.W4Data;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.exception.ResourceNotFoundException;
import com.apv.chronotrack.exception.UnauthorizedException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.models.FilingStatus;
import com.apv.chronotrack.models.PayStub;
import com.apv.chronotrack.models.PayrollRun;
import com.apv.chronotrack.models.User;
import com.apv.chronotrack.payroll.IrsPdfForm;
import com.apv.chronotrack.payroll.UsAddress;
import com.apv.chronotrack.repository.PayStubRepository;
import com.apv.chronotrack.repository.UserRepository;
import com.lowagie.text.Chunk;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.FontFactory;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.Rectangle;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * Produces the printable payroll documents: pay stubs (Jornixs layout) and the official
 * IRS forms W-4, 941, 940 and W-2 filled in with the company's figures.
 */
@Service
@RequiredArgsConstructor
public class PayrollPdfService {

    private static final DateTimeFormatter US_DATE = DateTimeFormatter.ofPattern("MM/dd/yyyy");
    private static final Color LIGHT = new Color(235, 238, 243);
    private static final Font TITLE = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 16);
    private static final Font H2 = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 11);
    private static final Font BOLD = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 9);
    private static final Font BODY = FontFactory.getFont(FontFactory.HELVETICA, 9);
    private static final Font SMALL = FontFactory.getFont(FontFactory.HELVETICA, 7.5f, Color.DARK_GRAY);
    private static final Font NET = FontFactory.getFont(FontFactory.HELVETICA_BOLD, 13);

    private final UserRepository userRepository;
    private final PayStubRepository stubRepository;
    private final PayrollService payrollService;
    private final PayrollFormsService formsService;
    private final W4Service w4Service;

    // ================================================================== pay stubs

    /** One pay stub. Administrators can open any stub of their company; workers only their own. */
    @Transactional(readOnly = true)
    public byte[] payStubPdf(User caller, Long stubId) {
        PayStub stub = payrollService.stubFor(caller, stubId);
        return buildDocument(document -> writePayStub(document, stub));
    }

    /** Every pay stub of a payroll run, one per page. */
    @Transactional(readOnly = true)
    public byte[] runPayStubsPdf(User admin, Long runId) {
        PayrollRun run = payrollService.runOf(admin, runId);
        return buildDocument(document -> {
            boolean first = true;
            for (PayStub stub : run.getStubs()) {
                if (!first) {
                    document.newPage();
                }
                writePayStub(document, stub);
                first = false;
            }
        });
    }

    private void writePayStub(Document document, PayStub stub) {
        PayrollRun run = stub.getRun();
        Company company = run.getCompany();
        User employee = stub.getUser();
        W4Data w4 = w4Service.read(employee);
        List<PayStub> yearToDate = stubRepository.findByUserAndTaxYear(employee, stub.getTaxYear()).stream()
                .filter(other -> other.getPayDate().isBefore(stub.getPayDate())
                        || (other.getPayDate().isEqual(stub.getPayDate()) && other.getId() <= stub.getId()))
                .toList();

        // Header: company on the left, document title on the right
        PdfPTable header = new PdfPTable(new float[]{3, 2});
        header.setWidthPercentage(100);
        PdfPCell companyCell = borderless();
        companyCell.addElement(new Paragraph(nz(company.getCompanyName()), H2));
        UsAddress companyAddress = UsAddress.parse(company.getAddress());
        companyCell.addElement(new Paragraph(companyAddress.street(), BODY));
        if (!companyAddress.cityStateZip().isBlank()) {
            companyCell.addElement(new Paragraph(companyAddress.cityStateZip(), BODY));
        }
        if (company.getPhoneNumber() != null && !company.getPhoneNumber().isBlank()) {
            companyCell.addElement(new Paragraph("Phone: " + company.getPhoneNumber(), BODY));
        }
        header.addCell(companyCell);
        PdfPCell titleCell = borderless();
        titleCell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        Paragraph title = new Paragraph("EARNINGS STATEMENT", TITLE);
        title.setAlignment(Element.ALIGN_RIGHT);
        titleCell.addElement(title);
        Paragraph payDate = new Paragraph("Pay date: " + stub.getPayDate().format(US_DATE), BOLD);
        payDate.setAlignment(Element.ALIGN_RIGHT);
        titleCell.addElement(payDate);
        Paragraph period = new Paragraph("Pay period: " + run.getPeriodStart().format(US_DATE) + " - " + run.getPeriodEnd().format(US_DATE), BODY);
        period.setAlignment(Element.ALIGN_RIGHT);
        titleCell.addElement(period);
        header.addCell(titleCell);
        document.add(header);
        document.add(spacer(8));

        // Employee
        PdfPTable employeeTable = new PdfPTable(new float[]{3, 2});
        employeeTable.setWidthPercentage(100);
        PdfPCell employeeCell = boxed();
        employeeCell.addElement(new Paragraph("EMPLOYEE", SMALL));
        employeeCell.addElement(new Paragraph(stub.getEmployeeName(), BOLD));
        if (w4 != null) {
            employeeCell.addElement(new Paragraph(nz(w4.getStreetAddress()), BODY));
            employeeCell.addElement(new Paragraph(nz(w4.getCityStateZip()), BODY));
        }
        employeeTable.addCell(employeeCell);
        PdfPCell detailCell = boxed();
        detailCell.addElement(new Paragraph("SSN: " + maskSsn(w4 != null ? w4.getSsn() : null), BODY));
        detailCell.addElement(new Paragraph("Hourly rate: " + usd(stub.getHourlyRate()), BODY));
        detailCell.addElement(new Paragraph("Filing status: " + filingStatusLabel(w4), BODY));
        employeeTable.addCell(detailCell);
        document.add(employeeTable);
        document.add(spacer(10));

        // Earnings
        document.add(new Paragraph("Earnings", H2));
        PdfPTable earnings = new PdfPTable(new float[]{4, 1.5f, 1.5f, 2, 2});
        earnings.setWidthPercentage(100);
        earnings.setSpacingBefore(4);
        headerRow(earnings, "Description", "Hours", "Rate", "This period", "Year to date");
        row(earnings, "Regular", hours(stub.getRegularHours()), usd(stub.getHourlyRate()),
                usd(stub.getRegularPay()), usd(sum(yearToDate, PayStub::getRegularPay)));
        BigDecimal ytdOvertime = sum(yearToDate, PayStub::getOvertimePay);
        if (stub.getOvertimePay().signum() > 0 || ytdOvertime.signum() > 0) {
            row(earnings, "Overtime (1.5x)", hours(stub.getOvertimeHours()),
                    usd(stub.getHourlyRate().multiply(new BigDecimal("1.5"))),
                    usd(stub.getOvertimePay()), usd(ytdOvertime));
        }
        BigDecimal ytdOther = sum(yearToDate, PayStub::getOtherEarnings);
        if (stub.getOtherEarnings().signum() > 0 || ytdOther.signum() > 0) {
            row(earnings, stub.getOtherEarningsDescription() != null ? stub.getOtherEarningsDescription() : "Other earnings",
                    "", "", usd(stub.getOtherEarnings()), usd(ytdOther));
        }
        totalRow(earnings, "Gross pay", 3, usd(stub.getGrossPay()), usd(sum(yearToDate, PayStub::getGrossPay)));
        document.add(earnings);
        document.add(spacer(10));

        // Taxes and deductions
        document.add(new Paragraph("Taxes and deductions", H2));
        PdfPTable deductions = new PdfPTable(new float[]{7, 2, 2});
        deductions.setWidthPercentage(100);
        deductions.setSpacingBefore(4);
        headerRow(deductions, "Description", "This period", "Year to date");
        row(deductions, "Federal income tax", usd(stub.getFederalIncomeTax()), usd(sum(yearToDate, PayStub::getFederalIncomeTax)));
        row(deductions, "Social Security (6.2%)", usd(stub.getSocialSecurityTax()), usd(sum(yearToDate, PayStub::getSocialSecurityTax)));
        row(deductions, "Medicare (1.45%)", usd(stub.getMedicareTax()), usd(sum(yearToDate, PayStub::getMedicareTax)));
        BigDecimal ytdAdditional = sum(yearToDate, PayStub::getAdditionalMedicareTax);
        if (stub.getAdditionalMedicareTax().signum() > 0 || ytdAdditional.signum() > 0) {
            row(deductions, "Additional Medicare (0.9%)", usd(stub.getAdditionalMedicareTax()), usd(ytdAdditional));
        }
        BigDecimal ytdOtherDeductions = sum(yearToDate, PayStub::getOtherDeductions);
        if (stub.getOtherDeductions().signum() > 0 || ytdOtherDeductions.signum() > 0) {
            row(deductions, stub.getOtherDeductionsDescription() != null ? stub.getOtherDeductionsDescription() : "Other deductions",
                    usd(stub.getOtherDeductions()), usd(ytdOtherDeductions));
        }
        totalRow(deductions, "Total taxes and deductions", 1,
                usd(stub.getTotalEmployeeTaxes().add(stub.getOtherDeductions())),
                usd(sum(yearToDate, PayStub::getTotalEmployeeTaxes).add(ytdOtherDeductions)));
        document.add(deductions);
        document.add(spacer(12));

        // Net pay
        PdfPTable net = new PdfPTable(new float[]{7, 2, 2});
        net.setWidthPercentage(100);
        PdfPCell label = new PdfPCell(new Phrase("NET PAY", NET));
        label.setBackgroundColor(LIGHT);
        label.setPadding(8);
        net.addCell(label);
        net.addCell(amountCell(usd(stub.getNetPay()), NET, LIGHT, 8));
        net.addCell(amountCell(usd(sum(yearToDate, PayStub::getNetPay)), BOLD, LIGHT, 8));
        document.add(net);

        document.add(spacer(14));
        if (!stub.isHasW4()) {
            document.add(new Paragraph("No Form W-4 was on file for this payment: federal income tax was withheld as Single with no adjustments.", SMALL));
        }
        document.add(new Paragraph("This statement is a record of earnings and deductions. It is not a check.", SMALL));
    }

    // ================================================================== Form W-4

    @Transactional(readOnly = true)
    public byte[] ownW4Pdf(User worker) {
        return w4Pdf(fresh(worker.getId()));
    }

    @Transactional(readOnly = true)
    public byte[] w4PdfForWorker(Long workerId, User admin) {
        User worker = userRepository.findById(workerId)
                .orElseThrow(() -> new ResourceNotFoundException("Worker not found with ID: " + workerId));
        if (!worker.getCompany().getId().equals(fresh(admin.getId()).getCompany().getId())) {
            throw new UnauthorizedException("Access denied: this worker belongs to another company.");
        }
        return w4Pdf(worker);
    }

    private byte[] w4Pdf(User employee) {
        W4Data w4 = w4Service.read(employee);
        if (w4 == null) {
            throw new BusinessRuleException("This employee has not completed a Form W-4 yet.");
        }
        Company company = employee.getCompany();
        int signedYear = w4.getSignedDate() != null ? LocalDate.parse(w4.getSignedDate()).getYear() : LocalDate.now().getYear();
        // Use the form of the year the W-4 was signed, or the closest edition bundled.
        IrsPdfForm form = IrsPdfForm.open("fw4", IrsPdfForm.closestAvailableYear("fw4", signedYear));

        String firstAndInitial = w4.getFirstName() + (hasText(w4.getMiddleInitial()) ? " " + w4.getMiddleInitial().toUpperCase() : "");
        form.text("Step1a[0].f1_01[0]", firstAndInitial)
                .text("Step1a[0].f1_02[0]", w4.getLastName())
                .text("Step1a[0].f1_03[0]", w4.getStreetAddress())
                .text("Step1a[0].f1_04[0]", w4.getCityStateZip())
                .text("Page1[0].f1_05[0]", w4.getSsn());
        FilingStatus status = w4.getFilingStatus() != null ? w4.getFilingStatus() : FilingStatus.SINGLE_OR_MFS;
        form.check(switch (status) {
            case SINGLE_OR_MFS -> "Page1[0].c1_1[0]";
            case MARRIED_JOINTLY -> "Page1[0].c1_1[1]";
            case HEAD_OF_HOUSEHOLD -> "Page1[0].c1_1[2]";
        });
        if (w4.isMultipleJobs()) {
            form.check("Page1[0].c1_2[0]");
        }
        form.text("Step3_ReadOrder[0].f1_06[0]", wholeDollars(w4.getQualifyingChildrenAmount()))
                .text("Step3_ReadOrder[0].f1_07[0]", wholeDollars(w4.getOtherDependentsAmount()))
                .text("Page1[0].f1_08[0]", wholeDollars(w4.getDependentsTotal()))
                .text("Page1[0].f1_09[0]", wholeDollars(w4.getOtherIncome()))
                .text("Page1[0].f1_10[0]", wholeDollars(w4.getDeductions()))
                .text("Page1[0].f1_11[0]", wholeDollars(w4.getExtraWithholding()));
        if (w4.isExempt()) {
            form.check("Page1[0].c1_3[0]");
        }
        // Employers only
        UsAddress employer = UsAddress.parse(company.getAddress());
        form.text("Page1[0].f1_12[0]", joinLines(company.getCompanyName(), joinComma(employer.street(), employer.cityStateZip())))
                .text("Page1[0].f1_13[0]", employee.getHireDate() != null ? employee.getHireDate().format(US_DATE) : null)
                .text("Page1[0].f1_14[0]", formatEin(company.getEin()));
        return form.toEditablePdf();
    }

    // ================================================================== Form 941

    @Transactional(readOnly = true)
    public byte[] form941Pdf(User admin, int year, int quarter, BigDecimal deposits) {
        Form941Dto data = formsService.form941(admin, year, quarter, deposits);
        User freshAdmin = fresh(admin.getId());
        Company company = freshAdmin.getCompany();
        UsAddress address = UsAddress.parse(company.getAddress());
        String[] ein = splitEin(company.getEin());

        IrsPdfForm form = IrsPdfForm.open("f941", year);
        form.text("Header[0].EntityArea[0].f1_1[0]", ein[0])
                .text("Header[0].EntityArea[0].f1_2[0]", ein[1])
                .text("Header[0].EntityArea[0].f1_3[0]", company.getCompanyName())
                .text("Header[0].EntityArea[0].f1_5[0]", address.street())
                .text("Header[0].EntityArea[0].f1_6[0]", address.city())
                .text("Header[0].EntityArea[0].f1_7[0]", address.state())
                .text("Header[0].EntityArea[0].f1_8[0]", address.zip())
                .check("ReportForQuarter[0].c1_1[" + (quarter - 1) + "]");

        // Part 1
        form.text("Page1[0].f1_12[0]", String.valueOf(data.getLine1EmployeeCount()));
        form.money("Page1[0].f1_13[0]", "Page1[0].f1_14[0]", data.getLine2Wages());
        form.money("Page1[0].f1_15[0]", "Page1[0].f1_16[0]", data.getLine3FederalIncomeTax());
        form.money("Page1[0].f1_17[0]", "Page1[0].f1_18[0]", data.getLine5aWages());
        form.money("Page1[0].f1_19[0]", "Page1[0].f1_20[0]", data.getLine5aTax());
        form.money("Page1[0].f1_25[0]", "Page1[0].f1_26[0]", data.getLine5cWages());
        form.money("Page1[0].f1_27[0]", "Page1[0].f1_28[0]", data.getLine5cTax());
        form.money("Page1[0].f1_29[0]", "Page1[0].f1_30[0]", nonZero(data.getLine5dWages()));
        form.money("Page1[0].f1_31[0]", "Page1[0].f1_32[0]", nonZero(data.getLine5dTax()));
        form.money("Page1[0].f1_33[0]", "Page1[0].f1_34[0]", data.getLine5eTotal());
        form.money("Page1[0].f1_37[0]", "Page1[0].f1_38[0]", data.getLine6TotalBeforeAdjustments());
        form.money("Page1[0].f1_39[0]", "Page1[0].f1_40[0]", nonZero(data.getLine7FractionsOfCents()));
        form.money("Page1[0].f1_45[0]", "Page1[0].f1_46[0]", data.getLine10TotalAfterAdjustments());
        form.money("Page1[0].f1_49[0]", "Page1[0].f1_50[0]", data.getLine12TotalTaxes());
        form.money("Page1[0].f1_51[0]", "Page1[0].f1_52[0]", data.getLine13Deposits());
        form.money("Page1[0].f1_53[0]", "Page1[0].f1_54[0]", data.getLine14BalanceDue());
        form.money("Page1[0].f1_55[0]", "Page1[0].f1_56[0]", data.getLine15Overpayment());

        // Page 2 header and Part 2
        form.text("Page2[0].Name_ReadOrder[0].f1_3[0]", company.getCompanyName())
                .text("Page2[0].EIN_Number[0].f1_1[0]", ein[0])
                .text("Page2[0].EIN_Number[0].f1_2[0]", ein[1]);
        if (data.isUnder2500()) {
            form.check("Page2[0].c2_1[0]");
        } else {
            form.check("Page2[0].c2_1[1]");
            form.money("Page2[0].f2_1[0]", "Page2[0].f2_2[0]", data.getMonth1Liability());
            form.money("Page2[0].f2_3[0]", "Page2[0].f2_4[0]", data.getMonth2Liability());
            form.money("Page2[0].f2_5[0]", "Page2[0].f2_6[0]", data.getMonth3Liability());
            form.money("Page2[0].f2_7[0]", "Page2[0].f2_8[0]", data.getLine12TotalTaxes());
        }
        // Part 4: no third-party designee. Part 5: who signs.
        form.check("Page2[0].c2_4[1]")
                .text("Page2[0].f2_13[0]", freshAdmin.getFullName())
                .text("Page2[0].f2_15[0]", company.getPhoneNumber());

        // Payment voucher (Form 941-V)
        form.text("Page3[0].EIN_Number[0].f1_1[0]", ein[0])
                .text("Page3[0].EIN_Number[0].f1_2[0]", ein[1])
                .text("Page3[0].f1_3[0]", company.getCompanyName())
                .text("Page3[0].f4_5[0]", address.street())
                .text("Page3[0].f4_6[0]", address.cityStateZip())
                .check("Line3_ReadOrder[0].c4_1[" + (quarter - 1) + "]");
        form.money("Page3[0].f4_2[0]", "Page3[0].f4_3[0]", data.getLine14BalanceDue());
        return form.toEditablePdf();
    }

    // ================================================================== Form 940

    @Transactional(readOnly = true)
    public byte[] form940Pdf(User admin, int year, BigDecimal deposits) {
        Form940Dto data = formsService.form940(admin, year, deposits);
        User freshAdmin = fresh(admin.getId());
        Company company = freshAdmin.getCompany();
        UsAddress address = UsAddress.parse(company.getAddress());
        String[] ein = splitEin(company.getEin());

        IrsPdfForm form = IrsPdfForm.open("f940", year);
        form.text("EntityArea[0].f1_1[0]", ein[0])
                .text("EntityArea[0].f1_2[0]", ein[1])
                .text("EntityArea[0].f1_3[0]", company.getCompanyName())
                .text("EntityArea[0].f1_5[0]", address.street())
                .text("EntityArea[0].f1_6[0]", address.city())
                .text("EntityArea[0].f1_7[0]", address.state())
                .text("EntityArea[0].f1_8[0]", address.zip());

        String state = company.getStateCode();
        if (state != null && state.length() == 2) {
            form.text("Page1[0].f1_12[0]", state.substring(0, 1)).text("Page1[0].f1_13[0]", state.substring(1));
        }
        form.money("Page1[0].f1_14[0]", "Page1[0].f1_15[0]", data.getLine3TotalPayments());
        form.money("Page1[0].f1_18[0]", "Page1[0].f1_19[0]", nonZero(data.getLine5PaymentsOver7000()));
        form.money("Page1[0].f1_20[0]", "Page1[0].f1_21[0]", nonZero(data.getLine6Subtotal()));
        form.money("Page1[0].f1_22[0]", "Page1[0].f1_23[0]", data.getLine7TaxableFutaWages());
        form.money("Page1[0].f1_24[0]", "Page1[0].f1_25[0]", data.getLine8FutaTax());
        form.money("Page1[0].f1_32[0]", "Page1[0].f1_33[0]", data.getLine12TotalFutaTax());
        form.money("Page1[0].f1_34[0]", "Page1[0].f1_35[0]", data.getLine13Deposits());
        form.money("Page1[0].f1_36[0]", "Page1[0].f1_37[0]", data.getLine14BalanceDue());
        form.money("Page1[0].f1_38[0]", "Page1[0].f1_39[0]", data.getLine15Overpayment());

        // Page 2 header and Part 5
        form.text("Page2[0].f2_1[0]", company.getCompanyName())
                .text("Page2[0].f2_2[0]", ein[0])
                .text("Page2[0].f2_3[0]", ein[1]);
        if (data.isQuarterlyBreakdownRequired()) {
            form.money("Page2[0].f2_4[0]", "Page2[0].f2_5[0]", nonZero(data.getQuarter1Liability()));
            form.money("Page2[0].f2_6[0]", "Page2[0].f2_7[0]", nonZero(data.getQuarter2Liability()));
            form.money("Page2[0].f2_8[0]", "Page2[0].f2_9[0]", nonZero(data.getQuarter3Liability()));
            form.money("Page2[0].f2_10[0]", "Page2[0].f2_11[0]", nonZero(data.getQuarter4Liability()));
            form.money("Page2[0].f2_12[0]", "Page2[0].f2_13[0]", data.getLine12TotalFutaTax());
        }
        // Part 6: no third-party designee. Part 7: who signs.
        form.check("Page2[0].c2_1[1]")
                .text("Page2[0].f2_17[0]", freshAdmin.getFullName())
                .text("Page2[0].f2_19[0]", company.getPhoneNumber());

        // Payment voucher (Form 940-V)
        form.text("Page3[0].Line1ReadOrder[0].f3_1[0]", ein[0])
                .text("Page3[0].Line1ReadOrder[0].f3_2[0]", ein[1])
                .text("Page3[0].f3_5[0]", company.getCompanyName())
                .text("Page3[0].f3_6[0]", address.street())
                .text("Page3[0].f3_7[0]", address.cityStateZip());
        form.money("Page3[0].f3_3[0]", "Page3[0].f3_4[0]", data.getLine14BalanceDue());
        return form.toEditablePdf();
    }

    // ================================================================== Form W-2

    /**
     * Copies B and C (employee) and Copy D (employer) of Form W-2.
     *
     * @param workerId one employee, or null for every employee paid in the year
     */
    @Transactional(readOnly = true)
    public byte[] w2Pdf(User admin, int year, Long workerId) {
        W2ReportDto report = formsService.w2Report(admin, year);
        Company company = fresh(admin.getId()).getCompany();
        List<byte[]> filled = new ArrayList<>();
        for (W2Dto w2 : report.getEmployees()) {
            if (workerId != null && !workerId.equals(w2.getWorkerId())) {
                continue;
            }
            User employee = fresh(w2.getWorkerId());
            filled.add(fillW2(company, w2, w4Service.read(employee), year));
        }
        if (filled.isEmpty()) {
            throw new BusinessRuleException("No W-2 wages were paid in " + year + (workerId != null ? " to this employee." : "."));
        }
        // fw2.pdf pages: 4 = Copy B, 5 = notice to employee, 6 = Copy C, 7 = instructions, 10 = Copy D.
        // Copy A (page 2) is left out on purpose: the downloadable version cannot be filed with the SSA.
        // Kept editable, so a box can be corrected in a PDF viewer before printing
        return IrsPdfForm.collectEditablePages(filled, 4, 5, 6, 7, 10);
    }

    private byte[] fillW2(Company company, W2Dto w2, W4Data w4, int year) {
        IrsPdfForm form = IrsPdfForm.open("fw2", year);
        UsAddress employer = UsAddress.parse(company.getAddress());
        String employerBlock = joinLines(company.getCompanyName(), employer.street(), employer.cityStateZip());

        String firstName;
        String lastName;
        String ssn = null;
        String employeeAddress = null;
        if (w4 != null) {
            firstName = w4.getFirstName() + (hasText(w4.getMiddleInitial()) ? " " + w4.getMiddleInitial().toUpperCase() : "");
            lastName = w4.getLastName();
            ssn = w4.getSsn();
            employeeAddress = joinLines(w4.getStreetAddress(), w4.getCityStateZip());
        } else {
            String name = w2.getEmployeeName().trim();
            int lastSpace = name.lastIndexOf(' ');
            firstName = lastSpace > 0 ? name.substring(0, lastSpace) : name;
            lastName = lastSpace > 0 ? name.substring(lastSpace + 1) : "";
        }

        for (String copy : List.of("CopyB", "CopyC", "CopyD")) {
            String section = copy + "_Top[0].";
            form.textIn(section, ".f2_01[0]", ssn)
                    .textIn(section, ".f2_02[0]", formatEin(company.getEin()))
                    .textIn(section, ".f2_03[0]", employerBlock)
                    .textIn(section, ".f2_05[0]", firstName)
                    .textIn(section, ".f2_06[0]", lastName)
                    .textIn(section, ".f2_08[0]", employeeAddress)
                    .textIn(section, ".f2_09[0]", IrsPdfForm.formatMoney(w2.getBox1Wages()))
                    .textIn(section, ".f2_10[0]", IrsPdfForm.formatMoney(w2.getBox2FederalIncomeTax()))
                    .textIn(section, ".f2_11[0]", IrsPdfForm.formatMoney(w2.getBox3SocialSecurityWages()))
                    .textIn(section, ".f2_12[0]", IrsPdfForm.formatMoney(w2.getBox4SocialSecurityTax()))
                    .textIn(section, ".f2_13[0]", IrsPdfForm.formatMoney(w2.getBox5MedicareWages()))
                    .textIn(section, ".f2_14[0]", IrsPdfForm.formatMoney(w2.getBox6MedicareTax()));
            if (w2.getBox12QualifiedOvertime().signum() > 0) {
                form.textIn(section, ".f2_20[0]", "TT")
                        .textIn(section, ".f2_21[0]", IrsPdfForm.formatMoney(w2.getBox12QualifiedOvertime()));
            }
        }
        return form.toEditablePdf();
    }

    // ================================================================== W-3 totals worksheet

    /** The totals to type into SSA Business Services Online (or copy onto the official red Form W-3). */
    @Transactional(readOnly = true)
    public byte[] w3TotalsPdf(User admin, int year) {
        W2ReportDto report = formsService.w2Report(admin, year);
        Company company = fresh(admin.getId()).getCompany();
        UsAddress address = UsAddress.parse(company.getAddress());
        W2Dto totals = report.getTotals();

        return buildDocument(document -> {
            document.add(new Paragraph("Form W-3 totals for tax year " + year, TITLE));
            document.add(new Paragraph("Worksheet for your records and for e-filing. This page is not Form W-3 and must not be mailed to the SSA.", SMALL));
            document.add(spacer(8));
            document.add(new Paragraph(nz(company.getCompanyName()), H2));
            document.add(new Paragraph(joinComma(address.street(), address.cityStateZip()), BODY));
            document.add(new Paragraph("EIN: " + formatEin(company.getEin()), BODY));
            document.add(spacer(10));

            PdfPTable boxes = new PdfPTable(new float[]{1.2f, 6, 2.5f});
            boxes.setWidthPercentage(100);
            headerRow(boxes, "Box", "Description", "Total");
            row(boxes, "c", "Total number of Forms W-2", String.valueOf(report.getEmployees().size()));
            row(boxes, "1", "Wages, tips, other compensation", usd(totals.getBox1Wages()));
            row(boxes, "2", "Federal income tax withheld", usd(totals.getBox2FederalIncomeTax()));
            row(boxes, "3", "Social security wages", usd(totals.getBox3SocialSecurityWages()));
            row(boxes, "4", "Social security tax withheld", usd(totals.getBox4SocialSecurityTax()));
            row(boxes, "5", "Medicare wages and tips", usd(totals.getBox5MedicareWages()));
            row(boxes, "6", "Medicare tax withheld", usd(totals.getBox6MedicareTax()));
            if (totals.getBox12QualifiedOvertime().signum() > 0) {
                row(boxes, "W-2 12", "Code TT: qualified overtime compensation (reported on each W-2)", usd(totals.getBox12QualifiedOvertime()));
            }
            document.add(boxes);
            document.add(spacer(12));

            document.add(new Paragraph("Forms W-2 included", H2));
            PdfPTable people = new PdfPTable(new float[]{4, 1.4f, 2, 2, 2, 2, 2, 2});
            people.setWidthPercentage(100);
            people.setSpacingBefore(4);
            headerRow(people, "Employee", "SSN", "Box 1", "Box 2", "Box 3", "Box 4", "Box 5", "Box 6");
            for (W2Dto w2 : report.getEmployees()) {
                row(people, w2.getEmployeeName(), w2.getSsnLast4() != null ? "***-**-" + w2.getSsnLast4() : "missing",
                        usd(w2.getBox1Wages()), usd(w2.getBox2FederalIncomeTax()), usd(w2.getBox3SocialSecurityWages()),
                        usd(w2.getBox4SocialSecurityTax()), usd(w2.getBox5MedicareWages()), usd(w2.getBox6MedicareTax()));
            }
            document.add(people);
            document.add(spacer(12));

            document.add(new Paragraph("How to file with the Social Security Administration", H2));
            document.add(new Paragraph("1. Go to ssa.gov/bso and sign in to Business Services Online.", BODY));
            document.add(new Paragraph("2. Choose W-2 Online and type in each employee's Form W-2 from the copies Jornixs printed. The SSA creates Form W-3 for you; its totals must match this page.", BODY));
            document.add(new Paragraph("3. Submit by January 31. Give Copies B and C to each employee by the same date.", BODY));
            document.add(new Paragraph("Filing on paper instead requires the official red Copy A and Form W-3 ordered from the IRS; copies printed from a PDF are not accepted.", SMALL));
        });
    }

    // ================================================================== helpers

    private interface DocumentBody {
        void write(Document document);
    }

    private byte[] buildDocument(DocumentBody body) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Document document = new Document(PageSize.LETTER, 40, 40, 40, 40);
        PdfWriter.getInstance(document, out);
        document.open();
        body.write(document);
        document.close();
        return out.toByteArray();
    }

    private User fresh(Long userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found."));
    }

    private static PdfPCell borderless() {
        PdfPCell cell = new PdfPCell();
        cell.setBorder(Rectangle.NO_BORDER);
        return cell;
    }

    private static PdfPCell boxed() {
        PdfPCell cell = new PdfPCell();
        cell.setPadding(6);
        cell.setBorderColor(Color.LIGHT_GRAY);
        return cell;
    }

    private static Paragraph spacer(float height) {
        Paragraph p = new Paragraph(new Chunk(" ", FontFactory.getFont(FontFactory.HELVETICA, 2)));
        p.setSpacingAfter(height);
        return p;
    }

    private static void headerRow(PdfPTable table, String... labels) {
        for (int i = 0; i < labels.length; i++) {
            PdfPCell cell = new PdfPCell(new Phrase(labels[i], BOLD));
            cell.setBackgroundColor(LIGHT);
            cell.setPadding(5);
            cell.setHorizontalAlignment(i == 0 ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT);
            table.addCell(cell);
        }
    }

    /** First column is text, the rest are right-aligned figures. */
    private static void row(PdfPTable table, String... values) {
        for (int i = 0; i < values.length; i++) {
            PdfPCell cell = new PdfPCell(new Phrase(values[i], BODY));
            cell.setPadding(4);
            cell.setBorderColor(Color.LIGHT_GRAY);
            cell.setHorizontalAlignment(i == 0 ? Element.ALIGN_LEFT : Element.ALIGN_RIGHT);
            table.addCell(cell);
        }
    }

    private static void totalRow(PdfPTable table, String label, int labelColspan, String current, String yearToDate) {
        PdfPCell labelCell = new PdfPCell(new Phrase(label, BOLD));
        labelCell.setColspan(labelColspan);
        labelCell.setPadding(5);
        table.addCell(labelCell);
        table.addCell(amountCell(current, BOLD, null, 5));
        table.addCell(amountCell(yearToDate, BOLD, null, 5));
    }

    private static PdfPCell amountCell(String text, Font font, Color background, float padding) {
        PdfPCell cell = new PdfPCell(new Phrase(text, font));
        cell.setHorizontalAlignment(Element.ALIGN_RIGHT);
        cell.setVerticalAlignment(Element.ALIGN_MIDDLE);
        cell.setPadding(padding);
        if (background != null) {
            cell.setBackgroundColor(background);
        }
        return cell;
    }

    private static BigDecimal sum(List<PayStub> stubs, Function<PayStub, BigDecimal> field) {
        return stubs.stream().map(field).reduce(BigDecimal.ZERO, BigDecimal::add).setScale(2, RoundingMode.HALF_UP);
    }

    private static String usd(BigDecimal amount) {
        return "$" + IrsPdfForm.formatMoney(amount != null ? amount : BigDecimal.ZERO);
    }

    private static String hours(BigDecimal value) {
        return value.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    /** Amounts on Form W-4 are whole dollars; blank when not provided or zero. */
    private static String wholeDollars(BigDecimal amount) {
        if (amount == null || amount.signum() == 0) {
            return null;
        }
        return amount.stripTrailingZeros().scale() <= 0
                ? amount.setScale(0, RoundingMode.UNNECESSARY).toPlainString()
                : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal nonZero(BigDecimal amount) {
        return amount == null || amount.signum() == 0 ? null : amount;
    }

    private static String maskSsn(String ssn) {
        if (ssn == null || ssn.length() < 4) {
            return "not on file";
        }
        return "***-**-" + ssn.substring(ssn.length() - 4);
    }

    private static String filingStatusLabel(W4Data w4) {
        if (w4 == null || w4.getFilingStatus() == null) {
            return "Single (no W-4)";
        }
        if (w4.isExempt()) {
            return "Exempt";
        }
        return switch (w4.getFilingStatus()) {
            case SINGLE_OR_MFS -> "Single / Married filing separately";
            case MARRIED_JOINTLY -> "Married filing jointly";
            case HEAD_OF_HOUSEHOLD -> "Head of household";
        };
    }

    /** {"12", "3456789"} from "12-3456789"; blanks when the EIN is missing or malformed. */
    static String[] splitEin(String ein) {
        String digits = ein != null ? ein.replaceAll("\\D", "") : "";
        if (digits.length() != 9) {
            return new String[]{"", ""};
        }
        return new String[]{digits.substring(0, 2), digits.substring(2)};
    }

    static String formatEin(String ein) {
        String[] parts = splitEin(ein);
        return parts[0].isEmpty() ? nz(ein) : parts[0] + "-" + parts[1];
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    private static String nz(String value) {
        return value != null ? value : "";
    }

    private static String joinLines(String... lines) {
        StringBuilder sb = new StringBuilder();
        for (String line : lines) {
            if (hasText(line)) {
                sb.append(sb.length() > 0 ? "\n" : "").append(line.trim());
            }
        }
        return sb.toString();
    }

    private static String joinComma(String... parts) {
        StringBuilder sb = new StringBuilder();
        for (String part : parts) {
            if (hasText(part)) {
                sb.append(sb.length() > 0 ? ", " : "").append(part.trim());
            }
        }
        return sb.toString();
    }
}
