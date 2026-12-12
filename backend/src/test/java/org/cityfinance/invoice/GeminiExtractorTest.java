package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.net.URI;
import static org.junit.jupiter.api.Assertions.*;

class GeminiExtractorTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void requestContainsOriginalPdfBytesAndStructuredInvoiceSchema() throws Exception {
        byte[] pdf = "%PDF-1.4 sample bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        JsonNode request = GeminiExtractor.buildRequest(pdf, "application/pdf", "extract invoice");
        JsonNode parts = request.path("contents").get(0).path("parts");
        JsonNode attachment = null;
        for (JsonNode part : parts) if (part.has("inline_data")) attachment = part.path("inline_data");
        assertNotNull(attachment);
        assertEquals("application/pdf", attachment.path("mime_type").asText());
        assertArrayEquals(pdf, Base64.getDecoder().decode(attachment.path("data").asText()));
        assertEquals("application/json", request.path("generationConfig").path("responseMimeType").asText());
        JsonNode properties = request.path("generationConfig").path("responseJsonSchema").path("properties");
        for (String field : List.of("vendorName", "vendorAddress", "vendorGstin", "buyerName", "buyerAddress", "buyerGstin", "invoiceNumber", "invoiceDate", "dueDate", "purchaseOrderNumber", "currency", "lineItems", "subtotal", "discount", "discountRate", "taxableValue", "taxRate", "cgst", "sgst", "igst", "tax", "shipping", "grandTotal", "paymentDetails", "evidence")) assertTrue(properties.has(field), "Missing structured field " + field);
        assertEquals("gemini-3.8-flash", GeminiExtractor.MODEL);
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-3.8-flash:generateContent", GeminiExtractor.ENDPOINT);
    }
    @Test void pdfPromptIncludesBoundedPageTextForEvidenceCitations() {
        String prompt = GeminiExtractor.prompt("Read the PDF.", false, List.of("Invoice Number INV-42", "Grand Total 129.60"));
        assertTrue(prompt.contains("PDF PAGE 1")); assertTrue(prompt.contains("Invoice Number INV-42"));
        assertTrue(prompt.contains("PDF PAGE 2")); assertTrue(prompt.contains("Grand Total 129.60"));
        assertFalse(GeminiExtractor.prompt("Read image.", true, List.of("must not appear")).contains("must not appear"));
    }
    @Test void geminiRequestHasBoundedTimeout() {
        var request = GeminiExtractor.buildApiRequest(URI.create(GeminiExtractor.ENDPOINT), "test-key", "{}");
        assertEquals(java.time.Duration.ofSeconds(25), request.timeout().orElseThrow());
    }

    @Test void missingConfigurationReturnsActionableFailureWithoutCallingGoogle() {
        GeminiExtractor extractor = new GeminiExtractor(AppConfig.loadFrom(List.of(), Map.of()));
        GeminiExtractor.Result result = extractor.extractPdf(new byte[]{1, 2, 3}, List.of("sample"));
        assertFalse(result.success()); assertTrue(result.message().contains("GEMINI_API_KEY")); assertTrue(result.invoice().evidence.isEmpty());
    }
    @Test void apiRequestUsesConfiguredKeyOnlyInGoogleApiHeader() {
        String testKey = "test-key-never-used-for-network";
        var request = GeminiExtractor.buildApiRequest(URI.create(GeminiExtractor.ENDPOINT), testKey, "{}");
        assertEquals(testKey, request.headers().firstValue("x-goog-api-key").orElseThrow());
        assertFalse(request.uri().toString().contains(testKey)); assertEquals("POST", request.method());
    }
    @Test void parsesFencedAndWrappedJsonIntoInvoiceAndEvidenceFields() throws Exception {
        String response = "```json\n{\"invoice\":{\"vendorName\":\"Northstar\",\"invoiceNumber\":\"NS-1\","
                + "\"subtotal\":500,\"evidence\":{\"vendorName\":{\"sourcePage\":1,\"sourceText\":\"Northstar\",\"confidence\":\"high\"}},"
                + "\"lineItems\":[{\"description\":\"Paper\",\"quantity\":2,\"unitPrice\":250,\"amount\":500,"
                + "\"evidence\":{\"amount\":{\"sourcePage\":1,\"sourceText\":\"500\",\"confidence\":\"high\"}}}]}}\n```";
        Invoice invoice = GeminiExtractor.parseInvoiceResponse(response);
        assertEquals("Northstar", invoice.vendorName); assertEquals("NS-1", invoice.invoiceNumber); assertEquals("500", invoice.subtotal);
        assertEquals("Northstar", invoice.evidence.get("vendorName").sourceText); assertEquals("2", invoice.lineItems.get(0).quantity);
        assertEquals("500", invoice.lineItems.get(0).evidence.get("amount").sourceText);
    }
    @Test void evidenceMovesToMatchingPageAndRejectsAQuoteForAnotherValue() {
        Invoice invoice = new Invoice(); invoice.grandTotal = "123.00";
        Invoice.Evidence correct = new Invoice.Evidence(); correct.sourcePage = 1; correct.sourceText = "Grand Total 123.00"; correct.confidence = "high";
        invoice.evidence.put("grandTotal", correct);
        Invoice.Evidence incorrect = new Invoice.Evidence(); incorrect.sourcePage = 1; incorrect.sourceText = "Subtotal 500.00"; incorrect.confidence = "high";
        invoice.evidence.put("subtotal", incorrect);
        GeminiExtractor.verifyEvidence(invoice, List.of("Subtotal 500.00", "Grand Total 123.00"), false);
        assertEquals(2, correct.sourcePage); assertTrue(correct.sourceVerified); assertFalse(incorrect.sourceVerified);
    }
    @Test void mapsCommonGoogleApiFailuresToActionableMessages() {
        assertTrue(GeminiExtractor.apiFailureMessage(403, "API key not valid").contains("rejected"));
        assertTrue(GeminiExtractor.apiFailureMessage(429, "RESOURCE_EXHAUSTED").contains("quota"));
        assertTrue(GeminiExtractor.apiFailureMessage(404, "Model not found").contains("model is unavailable"));
        assertTrue(GeminiExtractor.apiFailureMessage(503, "").contains("temporarily unavailable"));
    }
}
