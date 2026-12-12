package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MainTest {
    private Invoice sample(){Invoice i=new Invoice();i.vendorName="Northstar";i.invoiceNumber="NS-1";i.invoiceDate="2026-12-08";i.currency="INR";i.subtotal="100";i.taxRate="18";i.tax="18";i.grandTotal="118";return i;}
    @Test void localPdfFieldsAndLineItemsSupplementMissingGeminiFields() {
        Invoice ai = new Invoice();
        ai.vendorName = "Silverline";
        Invoice local = new Invoice();
        local.invoiceNumber = "SL-2026-0221";
        Invoice.Evidence quote = new Invoice.Evidence();
        quote.sourceText = "Invoice Number: SL-2026-0221";
        quote.sourcePage = 1;
        quote.sourceVerified = true;
        quote.method = "PDFBOX_LOCAL_FALLBACK";
        local.evidence.put("invoiceNumber", quote);
        Invoice.LineItem line = new Invoice.LineItem();
        line.description = "Office paper";
        local.lineItems.add(line);
        Main.mergeMissingLocalFields(ai, local);
        assertEquals("Silverline", ai.vendorName);
        assertEquals("SL-2026-0221", ai.invoiceNumber);
        assertSame(quote, ai.evidence.get("invoiceNumber"));
        assertEquals(1, ai.lineItems.size());
    }

    @Test void unchangedInvoiceDataCanRetainClerkReview(){assertTrue(Main.sameInvoiceData(sample(),sample()));}
    @Test void editingInvoiceAmountInvalidatesPriorReview(){Invoice before=sample(),after=sample();after.grandTotal="119";assertFalse(Main.sameInvoiceData(before,after));}
    @Test void editingLineItemInvalidatesPriorReview(){Invoice before=sample(),after=sample();Invoice.LineItem a=new Invoice.LineItem(),b=new Invoice.LineItem();a.id="line-1";b.id="line-1";a.quantity="1";b.quantity="2";before.lineItems.add(a);after.lineItems.add(b);assertFalse(Main.sameInvoiceData(before,after));}
    @Test void editedLineItemsCannotSubmitTheirOwnSourceEvidence() {
        Invoice previous = new Invoice();
        Invoice.LineItem saved = new Invoice.LineItem();
        saved.id = "saved-line";
        Invoice.Evidence trusted = new Invoice.Evidence();
        trusted.sourceText = "Office paper 1 10.00 10.00";
        saved.evidence.put("amount", trusted);
        previous.lineItems.add(saved);

        Invoice edited = new Invoice();
        Invoice.LineItem changed = new Invoice.LineItem();
        changed.id = "saved-line";
        Invoice.Evidence forged = new Invoice.Evidence();
        forged.sourceText = "forged";
        changed.evidence.put("amount", forged);
        Invoice.LineItem added = new Invoice.LineItem();
        added.id = "new-line";
        added.evidence.put("amount", forged);
        edited.lineItems.add(changed);
        edited.lineItems.add(added);

        Main.preserveLineItemEvidence(previous, edited);

        assertSame(trusted, edited.lineItems.get(0).evidence.get("amount"));
        assertTrue(edited.lineItems.get(1).evidence.isEmpty());
    }
    @Test void pdfFilenameValidationRejectsMissingOrInvalidExtensions() {
        assertTrue(Main.isPdfFilename("invoice.pdf"));
        assertTrue(Main.isPdfFilename("INVOICE.PDF"));
        assertFalse(Main.isPdfFilename("invoice"));
        assertFalse(Main.isPdfFilename(".pdf"));
        assertFalse(Main.isPdfFilename("invoice.pdf.exe"));
        assertFalse(Main.isPdfFilename(null));
    }
    @Test void uploadSignaturesMustMatchTheDeclaredFileType() {
        assertTrue(Main.matchesFileSignature(".pdf", "header %PDF-1.7".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertFalse(Main.matchesFileSignature(".pdf", "not really a pdf".getBytes(java.nio.charset.StandardCharsets.US_ASCII)));
        assertTrue(Main.matchesFileSignature(".png", new byte[]{(byte)0x89, 'P', 'N', 'G', 13, 10, 26, 10}));
        assertTrue(Main.matchesFileSignature(".jpg", new byte[]{(byte)0xff, (byte)0xd8, (byte)0xff}));
        assertTrue(Main.mimeMatchesExtension("application/octet-stream", ".pdf"));
        assertFalse(Main.mimeMatchesExtension("image/png", ".pdf"));
    }
    @Test void corruptPdfFailsInsteadOfProducingAnEmptySuccessfulResult() {
        assertThrows(Exception.class, () -> Main.readPdfPages("not a PDF".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
    @Test void unreadableAndPasswordProtectedPdfsProduceClearFailureMessages() throws Exception {
        assertTrue(Main.processingFailureMessage(new java.io.IOException("bad pdf")).contains("corrupted, incomplete, or password-protected"));
        byte[] encrypted;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var output = new java.io.ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.protect(new org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy("owner", "user", new org.apache.pdfbox.pdmodel.encryption.AccessPermission()));
            document.save(output); encrypted = output.toByteArray();
        }
        Exception passwordError = assertThrows(org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException.class, () -> Main.readPdfPages(encrypted));
        assertTrue(Main.processingFailureMessage(passwordError).contains("password-protected"));
    }
    @Test void pdfTextExtractionPreservesEveryPageBoundary() throws Exception {
        byte[] pdf;
        try (var document = new org.apache.pdfbox.pdmodel.PDDocument(); var output = new java.io.ByteArrayOutputStream()) {
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.addPage(new org.apache.pdfbox.pdmodel.PDPage());
            document.save(output);
            pdf = output.toByteArray();
        }
        assertEquals(2, Main.readPdfPages(pdf).size());
    }
}
