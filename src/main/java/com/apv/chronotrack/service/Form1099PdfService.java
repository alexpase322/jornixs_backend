package com.apv.chronotrack.service;

import com.apv.chronotrack.DTO.Nec1099PdfRequest;
import com.apv.chronotrack.DTO.W9Data;
import com.apv.chronotrack.exception.BusinessRuleException;
import com.apv.chronotrack.models.Company;
import com.apv.chronotrack.payroll.IrsPdfForm;
import com.apv.chronotrack.payroll.UsAddress;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Fills the official IRS Form 1099-NEC for contractors.
 *
 * <p>Only the copies a payer may print are produced: Copy B and Copy 2 for the recipient, with
 * the instructions for the recipient between them. Copy A for the IRS is not printable from a
 * PDF and is filed online.
 */
@Service
@RequiredArgsConstructor
public class Form1099PdfService {

    // f1099nec.pdf pages: 2 = Copy A, 3 = Copy 1, 4 = Copy B, 5 = instructions for recipient, 6 = Copy 2
    private static final int[] RECIPIENT_PAGES = {4, 5, 6};
    private static final List<String> RECIPIENT_COPIES = List.of("CopyB[0]", "Copy2[0]");

    private final Form1099Service formService;

    @Transactional(readOnly = true)
    public byte[] necPdf(com.apv.chronotrack.models.User admin, Nec1099PdfRequest request) {
        int year = request.getYear();
        Integer formYear = Form1099Service.formYear(year);
        if (formYear == null) {
            throw new BusinessRuleException("The official Form 1099-NEC for " + year + " is not included in Jornixs.");
        }
        Map<Long, Nec1099PdfRequest.Amount> entered = new HashMap<>();
        if (request.getAmounts() != null) {
            for (Nec1099PdfRequest.Amount amount : request.getAmounts()) {
                entered.put(amount.getWorkerId(), amount);
            }
        }
        BigDecimal threshold = Form1099Service.threshold(year);

        List<Form1099Service.Recipient> recipients = formService.recipients(admin, year);
        Company payer = recipients.isEmpty() ? null : recipients.get(0).user().getCompany();
        List<byte[]> filled = new ArrayList<>();
        boolean found = false;

        for (Form1099Service.Recipient recipient : recipients) {
            Long workerId = recipient.user().getId();
            boolean single = request.getWorkerId() != null;
            if (single && !request.getWorkerId().equals(workerId)) {
                continue;
            }
            found = true;
            Nec1099PdfRequest.Amount amount = entered.get(workerId);
            BigDecimal compensation = amount != null && amount.getNonemployeeCompensation() != null
                    ? amount.getNonemployeeCompensation()
                    : recipient.figures().getProposedCompensation();
            compensation = compensation.setScale(2, RoundingMode.HALF_UP);
            BigDecimal overtime = amount != null && amount.getOvertimeCompensation() != null
                    ? amount.getOvertimeCompensation().setScale(2, RoundingMode.HALF_UP)
                    : BigDecimal.ZERO;

            if (single) {
                if (compensation.signum() <= 0) {
                    throw new BusinessRuleException("Enter the amount you paid this contractor in " + year + " before printing the form.");
                }
            } else if (compensation.compareTo(threshold) < 0) {
                // "Print all" covers the contractors the form is required for
                continue;
            }
            if (Form1099Service.tinOf(recipient.w9()) == null) {
                throw new BusinessRuleException(recipient.figures().getRecipientName()
                        + " has no taxpayer identification number on file. The contractor must complete the W-9 in their profile first.");
            }
            if (overtime.compareTo(compensation) > 0) {
                throw new BusinessRuleException("Overtime compensation (box 1d) cannot be more than nonemployee compensation (box 1a) for "
                        + recipient.figures().getRecipientName() + ".");
            }
            filled.add(fill(formYear, year, payer, recipient, compensation, overtime));
        }

        if (request.getWorkerId() != null && !found) {
            throw new BusinessRuleException("This worker is not a 1099 contractor of your company.");
        }
        if (filled.isEmpty()) {
            throw new BusinessRuleException("No contractor reaches the $" + new DecimalFormat("#,##0").format(threshold)
                    + " reporting threshold for " + year + " with the amounts entered.");
        }
        // Kept editable, so a box can be corrected in a PDF viewer before printing
        return IrsPdfForm.collectEditablePages(filled, RECIPIENT_PAGES);
    }

    private byte[] fill(int formYear, int year, Company payer, Form1099Service.Recipient recipient,
                        BigDecimal compensation, BigDecimal overtime) {
        W9Data w9 = recipient.w9();
        UsAddress payerAddress = UsAddress.parse(payer.getAddress());
        UsAddress recipientAddress = UsAddress.of(w9.streetAddress(), w9.cityStateZip());
        // Payee statements may show a truncated TIN (Regulations section 301.6109-4)
        String recipientTin = truncateTin(Form1099Service.tinOf(w9), Form1099Service.usesEin(w9));

        IrsPdfForm form = IrsPdfForm.open(Form1099Service.FORM, formYear);
        for (String copy : RECIPIENT_COPIES) {
            form.textIn(copy, ".f2_1[0]", String.valueOf(year));
            // Payer
            form.textIn(copy, ".f2_2[0]", payer.getCompanyName());
            form.textIn(copy, ".f2_3[0]", payerAddress.street());
            form.textIn(copy, ".f2_5[0]", payerAddress.city());
            form.textIn(copy, ".f2_6[0]", payer.getPhoneNumber());
            form.textIn(copy, ".f2_7[0]", payerAddress.state());
            form.textIn(copy, ".f2_9[0]", payerAddress.zip());
            form.textIn(copy, ".f2_10[0]", payer.getEin());
            // Recipient
            form.textIn(copy, ".f2_11[0]", recipientTin);
            form.textIn(copy, ".f2_12[0]", recipient.figures().getRecipientName());
            form.textIn(copy, ".f2_13[0]", recipientAddress.street());
            form.textIn(copy, ".f2_15[0]", recipientAddress.city());
            form.textIn(copy, ".f2_16[0]", recipientAddress.state());
            form.textIn(copy, ".f2_18[0]", recipientAddress.zip());
            // Box 1a nonemployee compensation, box 1d overtime compensation
            form.textIn(copy, ".f2_20[0]", money(compensation));
            if (overtime.signum() > 0) {
                form.textIn(copy, ".f2_24[0]", money(overtime));
            }
        }
        return form.toEditablePdf();
    }

    private static String money(BigDecimal amount) {
        return new DecimalFormat("#,##0.00").format(amount);
    }

    /** "XXX-XX-1234" for an SSN, "XX-XXX1234" for an EIN. */
    static String truncateTin(String tin, boolean ein) {
        String digits = tin == null ? "" : tin.replaceAll("\\D", "");
        if (digits.length() < 4) {
            return tin;
        }
        String last4 = digits.substring(digits.length() - 4);
        return ein ? "XX-XXX" + last4 : "XXX-XX-" + last4;
    }
}
