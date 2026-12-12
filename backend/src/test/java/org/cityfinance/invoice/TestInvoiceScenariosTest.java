package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** Checks Java's independent review outcomes against the five supplied descriptive fixtures. */
class TestInvoiceScenariosTest {
    @TempDir Path temp;

    @Test void correctInvoicePassesIndependentChecks() throws Exception {
        String fixture = fixture("01-correct-invoice.txt");
        assertTrue(fixture.contains("Subtotal: 120.00"));
        Invoice invoice = base("Northwind Office Supplies Ltd.", "NW-2025-1042", "120.00", "9.60", "129.60");
        invoice.invoiceDate = "2025-03-01"; invoice.dueDate = "2025-03-31";
        invoice.lineItems.add(line("Recycled copy paper", "10", "12.00", "120.00"));
        addEvidence(invoice);
        invoice.verification = Verifier.verify(invoice, false);
        assertEquals("READY", Verifier.status(invoice.verification));
    }

    @Test void arithmeticMismatchNeedsReview() throws Exception {
        String fixture = fixture("02-arithmetic-mismatch.txt");
        assertTrue(fixture.contains("Grand total: 950.00"));
        Invoice invoice = base("Greenway Groundskeeping", "GW-8841", "850.00", "68.00", "950.00");
        invoice.invoiceDate = "2025-04-03"; invoice.dueDate = "2025-05-03";
        invoice.lineItems.add(line("Spring grounds maintenance", "1", "850.00", "850.00"));
        addEvidence(invoice);
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(check(invoice, "grand_total"));
        assertEquals("REVIEW", Verifier.status(invoice.verification));
    }

    @Test void missingMandatoryInformationNeedsReview() throws Exception {
        String fixture = fixture("03-missing-mandatory-information.txt");
        assertTrue(fixture.contains("Invoice number: (not shown)"));
        Invoice invoice = base(null, null, "400.00", null, null);
        invoice.invoiceDate = "2025-05-12";
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(check(invoice, "required_fields"));
        assertEquals("REVIEW", Verifier.status(invoice.verification));
    }

    @Test void caseOnlyDuplicateIsDetected() throws Exception {
        String fixture = fixture("04-potential-duplicate.txt");
        assertTrue(fixture.contains("nw-2025-1042"));
        Database db = new Database(temp.resolve("duplicate-fixture.db").toString());
        Invoice original = new Invoice(); original.vendorName = "Northwind Office Supplies Ltd."; original.invoiceNumber = "NW-2025-1042";
        db.insert(original);
        Invoice candidate = base("NORTHWIND OFFICE SUPPLIES LTD.", "nw-2025-1042", "120.00", "9.60", "129.60");
        candidate.verification = Verifier.verify(candidate, db.duplicate(candidate, 0));
        assertEquals("DUPLICATE", Verifier.status(candidate.verification));
    }

    @Test void uncertainIncompleteInvoiceNeedsReview() throws Exception {
        String fixture = fixture("05-difficult-incomplete-information.txt");
        assertTrue(fixture.contains("legibility uncertain"));
        Invoice invoice = base(null, null, null, null, "297.00");
        invoice.grandTotal = null; // the fixture explicitly says its apparent total is uncertain
        invoice.invoiceDate = null; invoice.lineItems = List.of();
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(check(invoice, "required_fields"));
        assertFalse(check(invoice, "evidence"));
        assertEquals("REVIEW", Verifier.status(invoice.verification));
    }

    private static String fixture(String name) throws Exception {
        Path path = Path.of("..", "test-invoices", name);
        assertTrue(Files.isRegularFile(path), "Missing supplied fixture " + path);
        return Files.readString(path);
    }
    private static Invoice base(String vendor, String number, String subtotal, String tax, String total) {
        Invoice invoice = new Invoice(); invoice.vendorName = vendor; invoice.invoiceNumber = number;
        invoice.invoiceDate = "2025-01-01"; invoice.currency = "USD"; invoice.taxRate = "8";
        invoice.subtotal = subtotal; invoice.tax = tax; invoice.grandTotal = total;
        return invoice;
    }
    private static Invoice.LineItem line(String description, String quantity, String price, String amount) {
        Invoice.LineItem line = new Invoice.LineItem(); line.description = description;
        line.quantity = quantity; line.unitPrice = price; line.amount = amount; return line;
    }
    private static void addEvidence(Invoice invoice) {
        for (String field : List.of("vendorName", "invoiceNumber", "invoiceDate", "dueDate", "currency", "subtotal", "taxRate", "tax", "grandTotal")) {
            String value = switch (field) {
                case "vendorName" -> invoice.vendorName; case "invoiceNumber" -> invoice.invoiceNumber;
                case "invoiceDate" -> invoice.invoiceDate; case "dueDate" -> invoice.dueDate; case "currency" -> invoice.currency;
                case "subtotal" -> invoice.subtotal; case "taxRate" -> invoice.taxRate;
                case "tax" -> invoice.tax; default -> invoice.grandTotal;
            };
            if (value != null) invoice.evidence.put(field, evidence(value));
        }
        for (Invoice.LineItem line : invoice.lineItems) for (String field : List.of("description", "quantity", "unitPrice", "amount")) {
            String value = switch (field) { case "description" -> line.description; case "quantity" -> line.quantity; case "unitPrice" -> line.unitPrice; default -> line.amount; };
            line.evidence.put(field, evidence(value));
        }
    }
    private static Invoice.Evidence evidence(String value) {
        Invoice.Evidence evidence = new Invoice.Evidence(); evidence.sourcePage = 1; evidence.sourceText = value;
        evidence.verifiedValue = value; evidence.confidence = "high"; evidence.method = "PDF_TEXT"; evidence.sourceVerified = true; return evidence;
    }
    private static boolean check(Invoice invoice, String code) {
        return invoice.verification.checks.stream().filter(item -> item.code.equals(code)).findFirst().orElseThrow().passed;
    }
}
