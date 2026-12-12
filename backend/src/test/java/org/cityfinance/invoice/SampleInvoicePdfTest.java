package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** Runs against the existing locally uploaded sample PDF when that ignored file is present. */
class SampleInvoicePdfTest {
    @Test void existingSamplePdfTextEvidenceAndIndependentCalculations() throws Exception {
        Path databaseFile = Path.of(System.getenv().getOrDefault("DB_PATH", "data/invoices.db"));
        Assumptions.assumeTrue(Files.exists(databaseFile), "No local invoice database/sample PDF in a clean checkout");
        Database database = new Database(databaseFile.toString());
        Invoice stored = database.all().stream().filter(i -> "sample_supplier_invoice.pdf".equals(i.originalFileName)).findFirst().orElse(null);
        Assumptions.assumeTrue(stored != null && Files.exists(Path.of("uploads", stored.storedFileName)), "Existing sample PDF is not available");

        List<String> pages = Main.readPdfPages(Files.readAllBytes(Path.of("uploads", stored.storedFileName)));
        String text = String.join("\n", pages);
        assertTrue(text.contains("NORTHSTAR OFFICE SUPPLIES"));
        assertTrue(text.contains("GSTIN: 29AABCN1234F1Z5"));
        assertTrue(text.contains("Invoice Number NS-2026-1048"));
        assertTrue(text.contains("PO-CC-7781"));
        assertTrue(text.contains("Subtotal INR 22,000.00"));
        assertTrue(text.contains("GST (18%) INR 3,960.00"));
        assertTrue(text.contains("Grand Total INR 25,960.00"));

        Invoice invoice = new Invoice();
        invoice.vendorName = "NORTHSTAR OFFICE SUPPLIES"; invoice.vendorGstin = "29AABCN1234F1Z5";
        invoice.invoiceNumber = "NS-2026-1048"; invoice.invoiceDate = "2026-12-08"; invoice.dueDate = "2027-01-07";
        invoice.purchaseOrderNumber = "PO-CC-7781"; invoice.currency = "INR"; invoice.subtotal = "22000.00";
        invoice.taxRate = "18"; invoice.tax = "3960.00"; invoice.grandTotal = "25960.00";
        addEvidence(invoice.evidence, "vendorName", invoice.vendorName, text); addEvidence(invoice.evidence, "vendorGstin", invoice.vendorGstin, text);
        addEvidence(invoice.evidence, "invoiceNumber", invoice.invoiceNumber, text); addEvidence(invoice.evidence, "invoiceDate", invoice.invoiceDate, "Invoice Date 08-Dec-2026");
        addEvidence(invoice.evidence, "dueDate", invoice.dueDate, "Due Date 07-Jan-2027"); addEvidence(invoice.evidence, "purchaseOrderNumber", invoice.purchaseOrderNumber, text);
        addEvidence(invoice.evidence, "currency", invoice.currency, "Subtotal INR 22,000.00"); addEvidence(invoice.evidence, "subtotal", invoice.subtotal, "Subtotal INR 22,000.00");
        addEvidence(invoice.evidence, "taxRate", invoice.taxRate, "GST (18%) INR 3,960.00"); addEvidence(invoice.evidence, "tax", invoice.tax, "GST (18%) INR 3,960.00");
        addEvidence(invoice.evidence, "grandTotal", invoice.grandTotal, "Grand Total INR 25,960.00");
        addLine(invoice, text, "A4 copier paper", "40", "250.00", "10000.00");
        addLine(invoice, text, "Black toner cartridge", "6", "1500.00", "9000.00");
        addLine(invoice, text, "Desk organiser", "10", "300.00", "3000.00");

        GeminiExtractor.verifyEvidence(invoice, pages, false);
        invoice.verification = Verifier.verify(invoice, false);
        assertEquals(3, invoice.lineItems.size());
        assertTrue(invoice.verification.checks.stream().allMatch(c -> c.passed), invoice.verification.checks.stream().map(c -> c.code + ": " + c.message).toList().toString());
        assertEquals("READY", Verifier.status(invoice.verification));
    }

    private static void addLine(Invoice invoice, String fullText, String prefix, String quantity, String price, String amount) {
        String lineText = fullText.lines().filter(line -> line.contains(prefix)).findFirst().orElseThrow();
        Invoice.LineItem line = new Invoice.LineItem(); line.id = prefix; line.description = lineText.substring(0, lineText.indexOf(quantity)).trim();
        line.quantity = quantity; line.unitPrice = price; line.amount = amount;
        addEvidence(line.evidence, "description", line.description, lineText); addEvidence(line.evidence, "quantity", quantity, lineText);
        addEvidence(line.evidence, "unitPrice", price, lineText); addEvidence(line.evidence, "amount", amount, lineText); invoice.lineItems.add(line);
    }
    private static void addEvidence(java.util.Map<String, Invoice.Evidence> map, String field, String value, String source) {
        Invoice.Evidence evidence = new Invoice.Evidence(); evidence.sourcePage = 1; evidence.sourceText = source;
        evidence.confidence = "high"; evidence.verifiedValue = value; map.put(field, evidence);
    }
}
