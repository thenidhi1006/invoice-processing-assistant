package org.cityfinance.invoice;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Renders a separate, read-only snapshot of the latest saved invoice for audit review. */
final class AuditReportPdf {
    private static final float WIDTH = PDRectangle.LETTER.getWidth();
    private static final float HEIGHT = PDRectangle.LETTER.getHeight();
    private static final float LEFT = 48;
    private static final float RIGHT = WIDTH - LEFT;
    private static final float BODY_BOTTOM = 56;
    private static final PDType1Font REGULAR = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
    private static final PDType1Font BOLD = new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD);

    private AuditReportPdf() {}

    static byte[] render(Invoice invoice) throws IOException {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            Writer writer = new Writer(document, invoice);
            writer.section("Invoice summary");
            writer.field("Vendor", invoice.vendorName); writer.field("Vendor address", invoice.vendorAddress); writer.field("Vendor GSTIN", invoice.vendorGstin);
            writer.field("Buyer", invoice.buyerName); writer.field("Buyer address", invoice.buyerAddress); writer.field("Buyer GSTIN", invoice.buyerGstin);
            writer.field("Invoice number", invoice.invoiceNumber); writer.field("Invoice date", invoice.invoiceDate); writer.field("Due date", invoice.dueDate);
            writer.field("Purchase order", invoice.purchaseOrderNumber); writer.field("Currency", invoice.currency);

            writer.section("Extracted amounts");
            writer.field("Subtotal", invoice.subtotal); writer.field("Discount", invoice.discount); writer.field("Discount rate", invoice.discountRate);
            writer.field("Taxable value", invoice.taxableValue); writer.field("Tax rate", invoice.taxRate); writer.field("CGST", invoice.cgst);
            writer.field("SGST", invoice.sgst); writer.field("IGST", invoice.igst); writer.field("Total tax", invoice.tax);
            writer.field("Shipping", invoice.shipping); writer.field("Grand total", invoice.grandTotal);
            writer.section("Payment information"); writer.field("Payment details", invoice.paymentDetails);

            writer.section("Line items");
            if (invoice.lineItems == null || invoice.lineItems.isEmpty()) writer.field("Line items", null);
            else for (int i = 0; i < invoice.lineItems.size(); i++) {
                Invoice.LineItem line = invoice.lineItems.get(i);
                writer.field("Line " + (i + 1) + " description", line == null ? null : line.description);
                if (line == null) continue;
                writer.field("HSN/SAC", line.hsnSac); writer.field("Quantity", line.quantity);
                writer.field("Unit price", line.unitPrice); writer.field("Line amount", line.amount);
                writer.field("Calculated line amount", line.calculatedAmount);
                writer.field("Line amount discrepancy", line.amountDiscrepancy);
            }

            writer.section("Java validation results");
            if (invoice.verification == null || invoice.verification.checks == null || invoice.verification.checks.isEmpty()) {
                writer.field("Validation", "No validation results are recorded.");
            } else for (Invoice.Check check : invoice.verification.checks) {
                writer.field((check.passed ? "PASS - " : "REVIEW - ") + check.code, check.message);
            }
            writer.section("Calculated totals");
            Invoice.Calculations calculations = invoice.calculations;
            writer.field("Calculated line subtotal", calculations == null ? null : calculations.lineSubtotal);
            writer.field("Calculated taxable value", calculations == null ? null : calculations.taxableValue);
            writer.field("Calculated tax", calculations == null ? null : calculations.taxAmount);
            writer.field("Calculated grand total", calculations == null ? null : calculations.grandTotal);

            writer.section("Source evidence");
            writer.field("Evidence status", evidenceSummary(invoice));
            if (invoice.evidence != null) for (Map.Entry<String, Invoice.Evidence> entry : invoice.evidence.entrySet())
                writer.evidence(entry.getKey(), entry.getValue());
            if (invoice.lineItems != null) for (int i = 0; i < invoice.lineItems.size(); i++) {
                Invoice.LineItem line = invoice.lineItems.get(i);
                if (line != null && line.evidence != null) for (Map.Entry<String, Invoice.Evidence> entry : line.evidence.entrySet())
                    writer.evidence("Line " + (i + 1) + " - " + entry.getKey(), entry.getValue());
            }
            writer.section("Review outcome");
            writer.field("Final status", status(invoice.status));
            writer.field("Duplicate result", duplicateMessage(invoice));
            writer.field("Clerk review", invoice.clerkReviewed ? "Reviewed" + (Verifier.present(invoice.reviewedAt) ? " on " + invoice.reviewedAt : "") : "Not marked as reviewed");
            writer.field("Extraction result", invoice.extractionMessage);
            writer.field("Warnings", warnings(invoice));
            writer.finish();
            document.save(output);
            return output.toByteArray();
        }
    }

    private static String evidenceSummary(Invoice invoice) {
        int count = 0, verified = 0;
        if (invoice.evidence != null) for (Invoice.Evidence e : invoice.evidence.values()) { if (e != null) { count++; if (e.sourceVerified) verified++; } }
        if (invoice.lineItems != null) for (Invoice.LineItem line : invoice.lineItems) if (line != null && line.evidence != null)
            for (Invoice.Evidence e : line.evidence.values()) { if (e != null) { count++; if (e.sourceVerified) verified++; } }
        return count == 0 ? "No source evidence is recorded." : verified + " of " + count + " evidence entries are marked source verified.";
    }

    private static String duplicateMessage(Invoice invoice) {
        if (invoice.verification != null && invoice.verification.checks != null)
            for (Invoice.Check check : invoice.verification.checks) if ("duplicate".equals(check.code)) return check.message;
        return "Duplicate check result is unavailable.";
    }

    private static String warnings(Invoice invoice) {
        List<String> warnings = new ArrayList<>();
        if ("REVIEW".equals(invoice.status)) warnings.add("Human review is required.");
        if ("DUPLICATE".equals(invoice.status)) warnings.add("Possible duplicate requires advisory review.");
        if (invoice.verification != null && invoice.verification.checks != null)
            for (Invoice.Check check : invoice.verification.checks) if (!check.passed) warnings.add(check.code + ": " + check.message);
        return warnings.isEmpty() ? "No validation warnings are recorded." : String.join("\n", warnings);
    }

    private static String status(String value) { return Verifier.present(value) ? value : "Not available"; }

    private static final class Writer {
        final PDDocument document;
        final Invoice invoice;
        PDPage page;
        PDPageContentStream stream;
        float y;
        Writer(PDDocument document, Invoice invoice) throws IOException { this.document = document; this.invoice = invoice; newPage(); }

        void newPage() throws IOException {
            if (stream != null) stream.close();
            page = new PDPage(PDRectangle.LETTER); document.addPage(page);
            stream = new PDPageContentStream(document, page);
            y = HEIGHT - 48;
            text(LEFT, y, 16, BOLD, "INVOICE AUDIT REPORT"); y -= 22;
            text(LEFT, y, 9, REGULAR, "Invoice " + show(invoice.invoiceNumber) + "  |  Record " + invoice.id + "  |  " + show(invoice.originalFileName));
            y -= 10; line(LEFT, y, RIGHT, y); y -= 18;
        }

        void finish() throws IOException {
            if (stream != null) stream.close();
            int total = document.getNumberOfPages();
            for (int i = 0; i < total; i++) {
                PDPage p = document.getPage(i);
                try (PDPageContentStream footer = new PDPageContentStream(document, p, PDPageContentStream.AppendMode.APPEND, true)) {
                    footer.setNonStrokingColor(110 / 255f, 120 / 255f, 132 / 255f); footer.beginText(); footer.setFont(REGULAR, 8);
                    footer.newLineAtOffset(LEFT, 30); footer.showText("Generated from saved application data. Original invoice file was not modified."); footer.endText();
                    footer.beginText(); footer.setFont(REGULAR, 8); footer.newLineAtOffset(RIGHT - 48, 30); footer.showText("Page " + (i + 1) + " of " + total); footer.endText();
                }
            }
        }

        void section(String title) throws IOException {
            ensure(30); y -= 3; text(LEFT, y, 11, BOLD, title); y -= 8;
            line(LEFT, y, RIGHT, y); y -= 14;
        }

        void field(String label, String value) throws IOException {
            List<String> wrapped = wrap(show(value), REGULAR, 9, RIGHT - LEFT - 150);
            if (wrapped.isEmpty()) wrapped = List.of("");
            boolean first = true;
            for (String line : wrapped) {
                ensure(14);
                if (first) text(LEFT, y, 9, BOLD, label);
                text(LEFT + 150, y, 9, REGULAR, line);
                y -= 11; first = false;
            }
            y -= 3;
        }

        void evidence(String label, Invoice.Evidence evidence) throws IOException {
            if (evidence == null) { field(label + " evidence", "No evidence recorded."); return; }
            String quote = show(evidence.sourceText);
            List<String> wrapped = wrap(quote, REGULAR, 9, RIGHT - LEFT - 12);
            String meta = "Page " + (evidence.sourcePage > 0 ? evidence.sourcePage : "unknown") + " | confidence " + show(evidence.confidence)
                    + " | " + (evidence.sourceVerified ? "marked verified" : "not verified") + (Verifier.present(evidence.method) ? " | " + evidence.method : "");
            ensure(36); text(LEFT, y, 9, BOLD, label); y -= 12; text(LEFT + 8, y, 8, REGULAR, meta); y -= 11;
            text(LEFT + 8, y, 9, REGULAR, "Source quote:"); y -= 11;
            if (wrapped.isEmpty()) wrapped = List.of("Not recorded");
            for (String quoteLine : wrapped) { ensure(12); text(LEFT + 8, y, 9, REGULAR, quoteLine); y -= 11; }
            y -= 6;
        }

        void ensure(float needed) throws IOException { if (y - needed < BODY_BOTTOM) newPage(); }
        void text(float x, float baseline, int size, PDType1Font font, String content) throws IOException {
            stream.beginText(); stream.setFont(font, size); stream.newLineAtOffset(x, baseline); stream.showText(pdfSafe(content)); stream.endText();
        }
        void line(float x1, float y1, float x2, float y2) throws IOException {
            stream.setStrokingColor(220 / 255f, 225 / 255f, 231 / 255f); stream.moveTo(x1, y1); stream.lineTo(x2, y2); stream.stroke();
        }
    }

    private static List<String> wrap(String value, PDType1Font font, int size, float maxWidth) throws IOException {
        List<String> lines = new ArrayList<>();
        for (String paragraph : value.split("\\R", -1)) {
            if (paragraph.isEmpty()) { lines.add(""); continue; }
            StringBuilder current = new StringBuilder();
            for (String word : paragraph.split("\\s+")) {
                String candidate = current.isEmpty() ? word : current + " " + word;
                if (font.getStringWidth(pdfSafe(candidate)) * size / 1000f > maxWidth && !current.isEmpty()) {
                    lines.add(current.toString()); current.setLength(0); current.append(word);
                } else {
                    current.setLength(0); current.append(candidate);
                }
            }
            if (!current.isEmpty()) lines.add(current.toString());
        }
        return lines;
    }

    private static String show(String value) { return Verifier.present(value) ? value : "Not extracted"; }
    private static String pdfSafe(String value) {
        StringBuilder safe = new StringBuilder();
        for (int cp : value.codePoints().toArray()) {
            if (cp >= 32 && cp <= 255 && cp != 0x7f) safe.append((char) cp);
            else safe.append(switch (cp) { case 0x2013, 0x2014, 0x2212 -> '-'; case 0x2018, 0x2019 -> '\''; case 0x201c, 0x201d -> '"'; case 0x20b9 -> "INR "; default -> '?'; });
        }
        return safe.toString();
    }
}
