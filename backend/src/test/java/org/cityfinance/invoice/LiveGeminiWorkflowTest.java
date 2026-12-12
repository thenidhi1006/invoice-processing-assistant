package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Opt-in live smoke test. It sends generated synthetic invoice data to Google Gemini. */
class LiveGeminiWorkflowTest {
    @TempDir Path temp;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    @EnabledIfSystemProperty(named = "gemini.live.test", matches = "true")
    void configuredGeminiExtractsSyntheticInvoiceAndExactReuploadReusesRecord() throws Exception {
        AppConfig config = AppConfig.load();
        String key = config.get("GEMINI_API_KEY", "");
        assertFalse(key.isBlank() || key.equals("your_gemini_api_key_here"), "A configured GEMINI_API_KEY is required for this live test.");

        Database db = new Database(temp.resolve("live-workflow.db").toString());
        Path uploads = Files.createDirectory(temp.resolve("uploads"));
        try (RunningApi api = new RunningApi(db, uploads, new GeminiExtractor(config))) {
            byte[] firstPdf = invoicePdf("LIVE-DEMO-001");
            HttpResponse<String> accepted = api.upload("live-demo-001.pdf", firstPdf);
            assertEquals(202, accepted.statusCode(), accepted.body());
            JsonNode acceptedInvoice = JSON.readTree(accepted.body());
            long id = acceptedInvoice.path("id").asLong();
            Invoice completed = awaitCompletion(api, id);
            assertFalse(completed.extractionFailed, completed.extractionMessage);
            assertEquals("DEMO OFFICE SUPPLIES", Verifier.normalized(completed.vendorName).toUpperCase(java.util.Locale.ROOT));
            assertEquals("LIVE-DEMO-001", completed.invoiceNumber);
            assertEquals("110.00", completed.grandTotal);
            assertFalse(completed.lineItems.isEmpty());
            assertNotNull(completed.verification);

            HttpResponse<String> repeated = api.upload("live-demo-001-copy.pdf", firstPdf);
            assertEquals(200, repeated.statusCode());
            assertEquals(id, JSON.readTree(repeated.body()).path("id").asLong());
            assertTrue(JSON.readTree(repeated.body()).path("exactDocumentDuplicate").asBoolean());
            assertEquals(1, db.all().size(), "An exact reupload must not create a record or call the extractor again.");

            byte[] differentPdf = invoicePdf("LIVE-DEMO-002");
            HttpResponse<String> different = api.upload("live-demo-002.pdf", differentPdf);
            assertEquals(202, different.statusCode());
            long secondId = JSON.readTree(different.body()).path("id").asLong();
            Invoice second = awaitCompletion(api, secondId);
            assertFalse(second.extractionFailed, second.extractionMessage);
            assertEquals("LIVE-DEMO-002", second.invoiceNumber);
            assertEquals(2, db.all().size());
        }
    }

    private static Invoice awaitCompletion(RunningApi api, long id) throws Exception {
        for (int attempt = 0; attempt < 240; attempt++) {
            HttpResponse<String> response = api.get("/api/invoices/" + id);
            assertEquals(200, response.statusCode());
            Invoice invoice = JSON.readValue(response.body(), Invoice.class);
            if (!"PROCESSING".equals(invoice.status)) return invoice;
            Thread.sleep(500);
        }
        fail("Gemini extraction remained in PROCESSING for two minutes.");
        return null;
    }

    private static byte[] invoicePdf(String invoiceNumber) throws Exception {
        try (PDDocument document = new PDDocument(); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            PDPage page = new PDPage(); document.addPage(page);
            try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.setLeading(18); stream.newLineAtOffset(60, 740);
                for (String line : new String[]{"DEMO OFFICE SUPPLIES", "Invoice Number: " + invoiceNumber, "Invoice Date: 2026-12-01", "Due Date: 2026-12-31", "Buyer: CITY FINANCE DEMO", "Currency: USD", "Paper reams 2 x 50.00 = 100.00", "Subtotal: 100.00", "Tax Rate: 10%", "Tax: 10.00", "Grand Total: 110.00", "Payment terms: Net 30"}) { stream.showText(line); stream.newLine(); }
                stream.endText();
            }
            document.save(bytes); return bytes.toByteArray();
        }
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app;
        private final int port;
        private final HttpClient http = HttpClient.newHttpClient();
        RunningApi(Database db, Path uploads, GeminiExtractor extractor) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Main.createApp(db, uploads, extractor); app.start(port);
        }
        HttpResponse<String> get(String path) throws Exception {
            return http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> upload(String filename, byte[] pdf) throws Exception {
            String boundary = "invoice-test-" + UUID.randomUUID();
            ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(pdf); body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(uri("/api/invoices/upload")).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        }
        private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
        @Override public void close() { app.stop(); }
    }
}
