package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class DatabaseTest {
    @TempDir Path temp;
    @Test void duplicateUsesNormalizedVendorAndInvoiceNumber() throws Exception {
        Database db=new Database(temp.resolve("records.db").toString());
        Invoice first=new Invoice();first.vendorName="Northwind  Office Supplies";first.invoiceNumber=" NW-1042 ";db.insert(first);
        Invoice second=new Invoice();second.vendorName="northwind office supplies";second.invoiceNumber="nw-1042";
        assertTrue(db.duplicate(second,0));
        assertFalse(db.duplicate(second,first.id));
    }

    @Test void differentInvoiceNumberOrVendorIsNotInheritedAsDuplicate() throws Exception {
        Database db = new Database(temp.resolve("different-invoices.db").toString());
        Invoice existing = new Invoice(); existing.vendorName = "Northstar Supplies"; existing.invoiceNumber = "NS-7"; db.insert(existing);
        Invoice differentNumber = new Invoice(); differentNumber.vendorName = "Northstar Supplies"; differentNumber.invoiceNumber = "NS-8";
        assertFalse(db.duplicate(differentNumber, 0));
        differentNumber.verification = Verifier.verify(differentNumber, db.duplicate(differentNumber, 0));
        assertEquals("REVIEW", Verifier.status(differentNumber.verification));
        assertTrue(differentNumber.verification.checks.stream().filter(check -> check.code.equals("duplicate")).findFirst().orElseThrow().passed);
        Invoice differentVendor = new Invoice(); differentVendor.vendorName = "Other Supplies"; differentVendor.invoiceNumber = "NS-7";
        assertFalse(db.duplicate(differentVendor, 0));
    }

    @Test void deletingInvoiceIsTransactionalAndClearsSurvivingDuplicateAdvisory() throws Exception {
        Database db = new Database(temp.resolve("delete-records.db").toString());
        Invoice original = new Invoice(); original.vendorName = "Northstar Supplies"; original.invoiceNumber = "NS-7"; original.storedFileName = "first.pdf";
        original.status = "READY"; db.insert(original);
        Invoice duplicate = new Invoice(); duplicate.vendorName = " northstar supplies "; duplicate.invoiceNumber = " ns-7 "; duplicate.storedFileName = "second.pdf";
        duplicate.verification = Verifier.verify(duplicate, true); duplicate.status = Verifier.status(duplicate.verification); db.insert(duplicate);
        assertTrue(db.duplicate(duplicate, duplicate.id));

        Database.DeleteResult deleted = db.delete(original.id);
        assertNotNull(deleted.invoice()); assertFalse(deleted.processing()); assertTrue(deleted.pdfExclusive());
        assertTrue(db.get(original.id).isEmpty());
        Invoice remaining = db.get(duplicate.id).orElseThrow();
        assertFalse(db.duplicate(remaining, remaining.id));
        assertEquals("EXTRACTION_INCOMPLETE", remaining.status);
        assertTrue(remaining.verification.checks.stream().filter(check -> check.code.equals("duplicate")).findFirst().orElseThrow().passed);
    }

    @Test void deletingDuplicateDoesNotMarkTaxComponentInvoiceIncomplete() throws Exception {
        Database db = new Database(temp.resolve("tax-components-delete.db").toString());
        Invoice original = completeTaxComponentInvoice("first.pdf");
        db.insert(original);
        Invoice duplicate = completeTaxComponentInvoice("second.pdf");
        duplicate.vendorName = " northstar supplies ";
        duplicate.invoiceNumber = " ns-tax-1 ";
        db.insert(duplicate);
        duplicate.verification = Verifier.verify(duplicate, true);
        duplicate.status = Verifier.status(duplicate.verification);
        db.update(duplicate);

        db.delete(original.id);
        Invoice remaining = db.get(duplicate.id).orElseThrow();

        assertEquals("REVIEW", remaining.status);
        assertTrue(remaining.verification.checks.stream()
                .filter(check -> "required_fields".equals(check.code)).findFirst().orElseThrow().passed);
    }

    private Invoice completeTaxComponentInvoice(String fileName) {
        Invoice invoice = new Invoice();
        invoice.vendorName = "Northstar Supplies";
        invoice.invoiceNumber = "NS-TAX-1";
        invoice.invoiceDate = "2026-12-08";
        invoice.currency = "INR";
        invoice.subtotal = "100.00";
        invoice.cgst = "9.00";
        invoice.sgst = "9.00";
        invoice.grandTotal = "118.00";
        invoice.storedFileName = fileName;
        invoice.status = "READY";
        return invoice;
    }

    @Test void deletionKeepsSharedPdfAndRefusesProcessingInvoices() throws Exception {
        Database db = new Database(temp.resolve("shared-delete.db").toString());
        Invoice first = new Invoice(); first.vendorName = "Vendor A"; first.invoiceNumber = "A-1"; first.storedFileName = "shared.pdf"; first.status = "REVIEW"; db.insert(first);
        Invoice second = new Invoice(); second.vendorName = "Vendor B"; second.invoiceNumber = "B-1"; second.storedFileName = "shared.pdf"; second.status = "REVIEW"; db.insert(second);
        assertFalse(db.delete(first.id).pdfExclusive());
        second.status = "PROCESSING"; db.update(second);
        Database.DeleteResult refused = db.delete(second.id);
        assertTrue(refused.processing());
        assertTrue(db.get(second.id).isPresent());
        assertNull(db.delete(999_999).invoice());
    }
}
