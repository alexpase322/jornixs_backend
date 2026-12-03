package com.apv.chronotrack.payroll;

import com.apv.chronotrack.exception.BusinessRuleException;
import com.lowagie.text.Document;
import com.lowagie.text.pdf.AcroFields;
import com.lowagie.text.pdf.PdfCopy;
import com.lowagie.text.pdf.PdfCopyFields;
import com.lowagie.text.pdf.PdfDictionary;
import com.lowagie.text.pdf.PdfName;
import com.lowagie.text.pdf.PdfReader;
import com.lowagie.text.pdf.PdfStamper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Fills one of the official IRS fillable PDFs bundled under resources/irs-forms.
 * Fields are addressed by the tail of their full name (for example
 * "Page1[0].f1_12[0]"), which must match exactly one field in the form.
 */
public class IrsPdfForm {

    /** The first tax year whose forms ship with Jornixs. */
    private static final int FIRST_BUNDLED_YEAR = 2026;

    private final PdfReader reader;
    private final PdfStamper stamper;
    private final AcroFields fields;
    private final Set<String> fieldNames;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();

    /**
     * Opens the blank form for a tax year.
     *
     * @param form the IRS file name without extension: "f941", "f940", "fw2" or "fw4"
     */
    public static IrsPdfForm open(String form, int year) {
        String resource = "/irs-forms/" + form + "-" + year + ".pdf";
        try (InputStream in = IrsPdfForm.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new BusinessRuleException("The official IRS form for tax year " + year
                        + " has not been added to Jornixs yet (" + form + ").");
            }
            return new IrsPdfForm(in);
        } catch (IOException e) {
            throw new IllegalStateException("Could not read IRS form " + resource, e);
        }
    }

    public static boolean isAvailable(String form, int year) {
        return IrsPdfForm.class.getResource("/irs-forms/" + form + "-" + year + ".pdf") != null;
    }

    /** The given year if that form is bundled, otherwise the closest earlier (or, failing that, later) year that is. */
    public static int closestAvailableYear(String form, int year) {
        for (int candidate = year; candidate >= FIRST_BUNDLED_YEAR; candidate--) {
            if (isAvailable(form, candidate)) {
                return candidate;
            }
        }
        for (int candidate = Math.max(year, FIRST_BUNDLED_YEAR); candidate <= year + 5; candidate++) {
            if (isAvailable(form, candidate)) {
                return candidate;
            }
        }
        return FIRST_BUNDLED_YEAR;
    }

    private IrsPdfForm(InputStream template) throws IOException {
        this.reader = new PdfReader(template);
        // IRS forms carry an XFA copy of the form. Remove it so every PDF viewer shows the
        // values written to the regular (AcroForm) fields.
        PdfDictionary acroForm = (PdfDictionary) PdfReader.getPdfObject(reader.getCatalog().get(PdfName.ACROFORM));
        if (acroForm != null) {
            acroForm.remove(new PdfName("XFA"));
        }
        this.stamper = new PdfStamper(reader, out);
        this.fields = stamper.getAcroFields();
        this.fieldNames = fields.getAllFields().keySet();
    }

    public IrsPdfForm text(String fieldSuffix, String value) {
        if (value == null || value.isBlank()) {
            return this;
        }
        set(resolve(fieldSuffix), value);
        return this;
    }

    /**
     * Fills the one field whose name contains {@code section} and ends with {@code fieldSuffix}.
     * Used for Form W-2, where every copy repeats the same boxes under a different section.
     */
    public IrsPdfForm textIn(String section, String fieldSuffix, String value) {
        if (value == null || value.isBlank()) {
            return this;
        }
        String match = null;
        for (String name : fieldNames) {
            if (name.contains(section) && name.endsWith(fieldSuffix)) {
                if (match != null) {
                    throw new IllegalStateException("Form field is ambiguous: " + section + " ... " + fieldSuffix);
                }
                match = name;
            }
        }
        if (match == null) {
            throw new IllegalStateException("Form field not found: " + section + " ... " + fieldSuffix);
        }
        set(match, value);
        return this;
    }

    /** Ticks a checkbox (or one option of a group of checkboxes). */
    public IrsPdfForm check(String fieldSuffix) {
        String name = resolve(fieldSuffix);
        for (String state : fields.getAppearanceStates(name)) {
            if (!"Off".equals(state)) {
                set(name, state);
                return this;
            }
        }
        throw new IllegalStateException("Checkbox has no 'on' state: " + name);
    }

    /** Writes an amount into a single box as "1,234.56". Blank when null. */
    public IrsPdfForm money(String fieldSuffix, BigDecimal amount) {
        if (amount == null) {
            return this;
        }
        return text(fieldSuffix, formatMoney(amount));
    }

    /** Writes an amount into the split dollars / cents boxes used by Forms 941 and 940. Blank when null. */
    public IrsPdfForm money(String dollarsSuffix, String centsSuffix, BigDecimal amount) {
        if (amount == null) {
            return this;
        }
        BigDecimal rounded = amount.setScale(2, RoundingMode.HALF_UP);
        boolean negative = rounded.signum() < 0;
        BigDecimal abs = rounded.abs();
        BigDecimal dollars = abs.setScale(0, RoundingMode.DOWN);
        int cents = abs.subtract(dollars).movePointRight(2).intValueExact();
        text(dollarsSuffix, (negative ? "-" : "") + new DecimalFormat("#,##0").format(dollars));
        text(centsSuffix, String.format("%02d", cents));
        return this;
    }

    /** Returns the filled form, still editable in a PDF viewer. */
    public byte[] toEditablePdf() {
        return finish(false);
    }

    /** Returns the filled form with the values printed onto the page (no longer editable). */
    public byte[] toFlattenedPdf() {
        return finish(true);
    }

    private byte[] finish(boolean flatten) {
        try {
            stamper.setFormFlattening(flatten);
            stamper.close();
            reader.close();
            return out.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not write the filled IRS form", e);
        }
    }

    private void set(String name, String value) {
        try {
            fields.setField(name, value);
        } catch (Exception e) {
            throw new IllegalStateException("Could not fill form field " + name, e);
        }
    }

    private String resolve(String suffix) {
        String match = null;
        for (String name : fieldNames) {
            if (name.endsWith(suffix)) {
                if (match != null) {
                    throw new IllegalStateException("Form field is ambiguous: " + suffix);
                }
                match = name;
            }
        }
        if (match == null) {
            throw new IllegalStateException("Form field not found: " + suffix);
        }
        return match;
    }

    public static String formatMoney(BigDecimal amount) {
        return new DecimalFormat("#,##0.00").format(amount.setScale(2, RoundingMode.HALF_UP));
    }

    /**
     * Builds one PDF from selected pages of several PDFs. Page numbers start at 1.
     * Used to assemble the W-2 copies of many employees into a single file to print.
     */
    /**
     * Joins the given pages of several filled forms into one PDF whose boxes can still be edited.
     *
     * <p>Forms filled for different people share their field names, and same-named fields in one
     * PDF all show the same value. The fields of each form are therefore renamed before joining.
     */
    public static byte[] collectEditablePages(List<byte[]> documents, int... pages) {
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            PdfCopyFields copy = new PdfCopyFields(result);
            List<Integer> pagesToKeep = new ArrayList<>();
            for (int page : pages) {
                pagesToKeep.add(page);
            }
            int index = 0;
            for (byte[] pdf : documents) {
                PdfReader source = new PdfReader(pdf);
                AcroFields sourceFields = source.getAcroFields();
                for (String name : new ArrayList<>(sourceFields.getAllFields().keySet())) {
                    // Only the last part of a field name can be renamed: "f2_12[0]" becomes "f2_12_n3[0]"
                    int dot = name.lastIndexOf('.');
                    String last = name.substring(dot + 1);
                    int bracket = last.indexOf('[');
                    String unique = bracket >= 0
                            ? last.substring(0, bracket) + "_n" + index + last.substring(bracket)
                            : last + "_n" + index;
                    sourceFields.renameField(name, name.substring(0, dot + 1) + unique);
                }
                copy.addDocument(source, pagesToKeep);
                index++;
            }
            copy.close();
            return result.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not assemble the PDF", e);
        }
    }

    public static byte[] collectPages(List<byte[]> documents, int... pages) {
        try {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            Document document = new Document();
            PdfCopy copy = new PdfCopy(document, result);
            document.open();
            for (byte[] pdf : documents) {
                PdfReader source = new PdfReader(pdf);
                for (int page : pages) {
                    copy.addPage(copy.getImportedPage(source, page));
                }
                copy.freeReader(source);
                source.close();
            }
            document.close();
            return result.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("Could not assemble the PDF", e);
        }
    }
}
