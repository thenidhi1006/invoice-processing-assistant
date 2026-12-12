package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class MainExtractionMessageTest {
    @TempDir Path temp;
    @Test void laterProcessingStagesPreserveGeminiSuccessMessage() {
        Invoice invoice = new Invoice();
        invoice.extractionMessage = "Gemini extracted invoice fields with PDF source quotes.";
        Main.advanceStage(invoice, "VERIFYING_CALCULATIONS", "Checking calculations.", true);
        Main.advanceStage(invoice, "PREPARING_REVIEW_RESULTS", "Preparing results.", true);
        assertEquals("Gemini extracted invoice fields with PDF source quotes.", invoice.extractionMessage);
        assertEquals("PREPARING_REVIEW_RESULTS", invoice.processingStage);
    }

    @Test void laterProcessingStagesPreserveGeminiFailureMessage() {
        Invoice invoice = new Invoice();
        invoice.extractionMessage = "Gemini API request failed (HTTP 400).";
        Main.advanceStage(invoice, "VERIFYING_CALCULATIONS", "Checking calculations.", true);
        assertEquals("Gemini API request failed (HTTP 400).", invoice.extractionMessage);
    }

    @Test void completedApiResponsesClearAndPersistLegacyPreparationMessages() throws Exception {
        Database db = new Database(temp.resolve("legacy-progress.db").toString());
        Invoice invoice = new Invoice(); invoice.status = "READY";
        invoice.extractionMessage = "Preparing the review page and source links.";
        db.insert(invoice);

        Invoice response = Main.prepareInvoiceResponse(db.get(invoice.id).orElseThrow(), db);

        assertNull(response.extractionMessage);
        assertNull(db.get(invoice.id).orElseThrow().extractionMessage, "The sanitized response must also repair persisted state.");
    }

    @Test void activePreparationStageIsNotClearedBeforeCompletion() throws Exception {
        Database db = new Database(temp.resolve("active-progress.db").toString());
        Invoice invoice = new Invoice(); invoice.status = "PROCESSING";
        invoice.processingStage = "PREPARING_REVIEW_RESULTS";
        invoice.extractionMessage = "Preparing the review page and source links.";
        db.insert(invoice);

        Invoice response = Main.prepareInvoiceResponse(db.get(invoice.id).orElseThrow(), db);

        assertEquals("PROCESSING", response.status);
        assertEquals("PREPARING_REVIEW_RESULTS", response.processingStage);
        assertEquals("Preparing the review page and source links.", response.extractionMessage);
    }

    @Test void failedExtractionStaysFailedAndRetryUpdatesTheSameRecord() throws Exception {
        Database db = new Database(temp.resolve("retry.db").toString());
        Invoice invoice = new Invoice(); invoice.status = "PROCESSING"; invoice.mimeType = "image/png";
        invoice.originalFileName = "source.png"; invoice.storedFileName = "source.png";
        db.insert(invoice);
        byte[] pngSignature = {(byte) 137, 80, 78, 71, 13, 10, 26, 10};
        GeminiExtractor failure = new GeminiExtractor(AppConfig.loadFrom(List.of(), Map.of())) {
            @Override public Result extractImage(byte[] bytes, String mime) { return new Result(new Invoice(), "Gemini service is temporarily unavailable (HTTP 503). Retry shortly.", false); }
        };

        Main.processUpload(db, invoice.id, pngSignature, "image/png", ".png", failure);
        Invoice failed = db.get(invoice.id).orElseThrow();
        assertEquals("EXTRACTION_FAILED", failed.status);
        assertTrue(failed.extractionFailed);
        assertTrue(failed.extractionMessage.contains("503"));
        assertNull(failed.vendorName);
        assertTrue(failed.evidence.isEmpty());

        failed.status = "PROCESSING"; failed.extractionFailed = false; db.update(failed);
        GeminiExtractor success = new GeminiExtractor(AppConfig.loadFrom(List.of(), Map.of())) {
            @Override public Result extractImage(byte[] bytes, String mime) {
                Invoice extracted = new Invoice(); extracted.vendorName = "Northstar";
                return new Result(extracted, "Gemini extracted invoice fields; review is required.", true);
            }
        };
        Main.processUpload(db, invoice.id, pngSignature, "image/png", ".png", success);
        Invoice retried = db.get(invoice.id).orElseThrow();
        assertEquals(invoice.id, retried.id);
        assertFalse(retried.extractionFailed);
        assertEquals("Northstar", retried.vendorName);
        assertEquals("EXTRACTION_INCOMPLETE", retried.status);
        assertEquals(1, db.all().size(), "Retry must not create a second invoice record.");
    }
}
