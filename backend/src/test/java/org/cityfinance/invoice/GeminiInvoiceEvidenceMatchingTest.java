package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class GeminiInvoiceEvidenceMatchingTest {
    @Test void missingAndStaleInvoiceEvidenceLinksToActualQuotesAndPages() {
        Invoice invoice = new Invoice();
        invoice.vendorName = "Silverline Office Systems";
        invoice.invoiceNumber = "SL-2026-0221";
        invoice.invoiceDate = "2026-12-12";
        invoice.currency = "INR";
        invoice.subtotal = "60000.00";
        invoice.cgst = "5220.00";
        invoice.sgst = "5220.00";
        invoice.grandTotal = "68440.00";
        Invoice.Evidence stale = new Invoice.Evidence();
        stale.sourcePage = 1; stale.sourceText = "Seller: Silverline Office Systems"; stale.confidence = "high";
        invoice.evidence.put("cgst", stale);
        Invoice.Evidence crossField = new Invoice.Evidence();
        crossField.sourcePage = 2; crossField.sourceText = "CGST: INR 5,220.00"; crossField.confidence = "high";
        invoice.evidence.put("sgst", crossField);
        List<String> pages = List.of(
                "Seller: Silverline Office Systems\nInvoice Number: SL-2026-0221\nInvoice Date: 12 December 2026",
                "Currency: INR\nSubtotal: INR 60,000.00\nCGST: INR 5,220.00\nSGST: INR 5,220.00\nGrand Total: INR 68,440.00");

        GeminiExtractor.verifyEvidence(invoice, pages, false);

        assertLinked(invoice, "vendorName", "Seller: Silverline Office Systems", 1);
        assertLinked(invoice, "invoiceNumber", "Invoice Number: SL-2026-0221", 1);
        assertLinked(invoice, "invoiceDate", "Invoice Date: 12 December 2026", 1);
        assertLinked(invoice, "currency", "Currency: INR", 2);
        assertLinked(invoice, "subtotal", "Subtotal: INR 60,000.00", 2);
        assertLinked(invoice, "cgst", "CGST: INR 5,220.00", 2);
        assertLinked(invoice, "sgst", "SGST: INR 5,220.00", 2);
        assertLinked(invoice, "grandTotal", "Grand Total: INR 68,440.00", 2);
    }

    @Test void repeatedNumericValueWithoutFieldContextRemainsUnverified() {
        Invoice invoice = new Invoice(); invoice.grandTotal = "500.00";
        GeminiExtractor.verifyEvidence(invoice, List.of("500.00", "500.00"), false);
        Invoice.Evidence evidence = invoice.evidence.get("grandTotal");
        assertNotNull(evidence);
        assertFalse(evidence.sourceVerified);
        assertEquals("uncertain", evidence.confidence);
    }

    private static void assertLinked(Invoice invoice, String field, String quote, int page) {
        Invoice.Evidence evidence = invoice.evidence.get(field);
        assertNotNull(evidence, field + " should have a source entry");
        assertEquals(quote, evidence.sourceText, field + " should retain the actual PDFBox quote");
        assertEquals(page, evidence.sourcePage, field + " should link to the correct page");
        String value = switch (field) {
            case "vendorName" -> invoice.vendorName; case "invoiceNumber" -> invoice.invoiceNumber;
            case "invoiceDate" -> invoice.invoiceDate; case "currency" -> invoice.currency;
            case "subtotal" -> invoice.subtotal; case "cgst" -> invoice.cgst;
            case "sgst" -> invoice.sgst; default -> invoice.grandTotal;
        };
        assertTrue(Verifier.evidenceValid(evidence, value), field + " evidence should be verified against the source");
    }
}
