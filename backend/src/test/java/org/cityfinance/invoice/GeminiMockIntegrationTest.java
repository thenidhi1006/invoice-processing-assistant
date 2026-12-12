package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class GeminiMockIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final byte[] PDF = "%PDF-1.4 mock original".getBytes(StandardCharsets.UTF_8);
    private static final String PAGE = "Northstar invoice NS-1 Paper 1234 2 250 500";

    @Test void successfulGeminiResponseMapsValuesAndPreservesInvoiceAndLineEvidenceAndBothPdfInputs() throws Exception {
        String invoiceJson = "{\"vendorName\":\"Northstar\",\"invoiceNumber\":\"NS-1\",\"subtotal\":500,"
                + "\"evidence\":{\"vendorName\":{\"sourcePage\":1,\"sourceText\":\"Northstar\",\"confidence\":\"high\"},"
                + "\"invoiceNumber\":{\"sourcePage\":1,\"sourceText\":\"NS-1\",\"confidence\":\"high\"},"
                + "\"subtotal\":{\"sourcePage\":1,\"sourceText\":\"500\",\"confidence\":\"high\"}},"
                + "\"lineItems\":[{\"description\":\"Paper\",\"hsnSac\":\"1234\",\"quantity\":2,\"unitPrice\":250,\"amount\":500,"
                + "\"evidence\":{\"description\":{\"sourcePage\":1,\"sourceText\":\"Paper\",\"confidence\":\"high\"},"
                + "\"hsnSac\":{\"sourcePage\":1,\"sourceText\":\"1234\",\"confidence\":\"high\"},"
                + "\"quantity\":{\"sourcePage\":1,\"sourceText\":\"2\",\"confidence\":\"high\"},"
                + "\"unitPrice\":{\"sourcePage\":1,\"sourceText\":\"250\",\"confidence\":\"high\"},"
                + "\"amount\":{\"sourcePage\":1,\"sourceText\":\"500\",\"confidence\":\"high\"}}}]}";
        ObjectNode requestSeen = JSON.createObjectNode();
        GeminiExtractor.Result result = invoke(200, candidate(invoiceJson), requestSeen);
        assertTrue(result.success(), result.message());
        assertEquals("Northstar", result.invoice().vendorName);
        assertEquals("NS-1", result.invoice().invoiceNumber);
        assertEquals("500", result.invoice().subtotal);
        assertTrue(result.message().contains("matched against the original PDF text"), result.message());
        assertEquals("Northstar", result.invoice().evidence.get("vendorName").sourceText);
        assertTrue(result.invoice().evidence.get("invoiceNumber").sourceVerified);
        assertEquals("Paper", result.invoice().lineItems.getFirst().description);
        assertTrue(result.invoice().lineItems.getFirst().evidence.get("amount").sourceVerified);
        assertTrue(result.invoice().lineItems.getFirst().evidence.get("hsnSac").sourceVerified);

        var parts = requestSeen.path("contents").get(0).path("parts");
        assertTrue(parts.toString().contains(PAGE), "PDFBox page text must be sent in the prompt");
        var inline = parts.findValue("inline_data");
        assertNotNull(inline, "Original PDF bytes must also be sent as inline data");
        assertEquals("application/pdf", inline.path("mime_type").asText());
        assertArrayEquals(PDF, Base64.getDecoder().decode(inline.path("data").asText()));
    }

    @Test void apiFailureReturnsClearFailureWithoutExtractedFields() throws Exception {
        GeminiExtractor.Result result = invoke(400, "{\"error\":{\"message\":\"bad request\"}}", null);
        assertFalse(result.success());
        assertTrue(result.message().contains("HTTP 400"));
        assertNull(result.invoice().vendorName);
        assertTrue(result.invoice().evidence.isEmpty());
    }

    @Test void invalidJsonReturnsClearFailureWithoutExtractedFields() throws Exception {
        GeminiExtractor.Result result = invoke(200, candidate("not json"), null);
        assertFalse(result.success());
        assertTrue(result.message().contains("invalid structured"));
        assertNull(result.invoice().vendorName);
    }

    @Test void emptyResponseReturnsClearFailureWithoutExtractedFields() throws Exception {
        GeminiExtractor.Result result = invoke(200, "{\"candidates\":[]}", null);
        assertFalse(result.success());
        assertTrue(result.message().contains("no invoice extraction result"));
        assertNull(result.invoice().vendorName);
    }

    @Test void temporary503IsRetriedAndSuccessfulExtractionIsReturned() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        GeminiExtractor.Result result = invokeSequence(new int[]{503, 200}, candidate("{\"vendorName\":\"Northstar\"}"), calls);
        assertTrue(result.success(), result.message());
        assertEquals("Northstar", result.invoice().vendorName);
        assertEquals(2, calls.get());
    }

    @Test void exhausted503RetriesReturnFailureAfterThreeRetries() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        GeminiExtractor.Result result = invokeSequence(new int[]{503, 503, 503, 503}, "{\"error\":{\"message\":\"unavailable\"}}", calls);
        assertFalse(result.success());
        assertTrue(result.message().contains("temporarily unavailable"));
        assertNull(result.invoice().vendorName);
        assertEquals(4, calls.get(), "One initial request plus three retries are allowed.");
    }

    @Test void incompleteStructuredExtractionDoesNotInventFields() throws Exception {
        GeminiExtractor.Result result = invoke(200, candidate("{\"vendorName\":\"Northstar\"}"), null);
        assertTrue(result.success(), result.message());
        assertEquals("Northstar", result.invoice().vendorName);
        assertNull(result.invoice().invoiceNumber);
        assertNull(result.invoice().grandTotal);
        assertTrue(result.invoice().lineItems.isEmpty());
    }

    private static String candidate(String text) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.putArray("candidates").addObject().putObject("content").putArray("parts").addObject().put("text", text);
        return JSON.writeValueAsString(root);
    }

    private static GeminiExtractor.Result invoke(int status, String responseBody, ObjectNode requestSeen) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/generateContent", exchange -> {
            byte[] request = exchange.getRequestBody().readAllBytes();
            if (requestSeen != null) synchronized (requestSeen) { requestSeen.setAll((ObjectNode) JSON.readTree(request)); }
            byte[] body = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            AppConfig config = AppConfig.loadFrom(List.of(), Map.of("GEMINI_API_KEY", "mock-test-key"));
            GeminiExtractor extractor = new GeminiExtractor(config, HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/generateContent"));
            return extractor.extractPdf(PDF, List.of(PAGE));
        } finally { server.stop(0); }
    }

    private static GeminiExtractor.Result invokeSequence(int[] statuses, String responseBody, AtomicInteger calls) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/generateContent", exchange -> {
            int index = Math.min(calls.getAndIncrement(), statuses.length - 1);
            byte[] body = (statuses[index] >= 200 && statuses[index] < 300 ? responseBody : "{\"error\":{\"message\":\"unavailable\"}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statuses[index], body.length);
            exchange.getResponseBody().write(body); exchange.close();
        });
        server.start();
        try {
            AppConfig config = AppConfig.loadFrom(List.of(), Map.of("GEMINI_API_KEY", "mock-test-key"));
            GeminiExtractor extractor = new GeminiExtractor(config, HttpClient.newHttpClient(), URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/generateContent"));
            return extractor.extractPdf(PDF, List.of(PAGE));
        } finally { server.stop(0); }
    }
}
