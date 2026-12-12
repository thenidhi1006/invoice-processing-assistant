package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.javalin.Javalin;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class MainApiWorkflowTest {
    @TempDir Path temp;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void differentInvoiceLayoutsUsePdfBoxFallbackThroughUploadPersistenceAndApiWhenGeminiReturns503() throws Exception {
        Path uploads = Files.createDirectory(temp.resolve("fallback-uploads"));
        Database db = new Database(temp.resolve("fallback.db").toString());
        AtomicInteger geminiCalls = new AtomicInteger();
        HttpServer unavailable = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        unavailable.createContext("/generateContent", exchange -> {
            geminiCalls.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            byte[] body = "{\"error\":{\"message\":\"temporarily unavailable\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(503, body.length); exchange.getResponseBody().write(body); exchange.close();
        });
        unavailable.start();
        try {
            GeminiExtractor extractor = new GeminiExtractor(
                    AppConfig.loadFrom(List.of(), Map.of("GEMINI_API_KEY", "mock-503-test-key")), HttpClient.newHttpClient(),
                    URI.create("http://127.0.0.1:" + unavailable.getAddress().getPort() + "/generateContent"));
            try (RunningApi api = new RunningApi(db, uploads, extractor)) {
                byte[] euro = invoicePdfLines(List.of(
                        "MERIDIAN WORKS GMBH", "Supplier: Meridian Works GmbH", "Supplier Address: 12 Hafenstrasse",
                        "Munich Bavaria 80331", "Customer: Central Research Institute", "Customer Address: 4 Elm Lane",
                        "Berlin Germany 10115", "Invoice No: MW-26-014", "Invoice Date: 14 February 2026",
                        "Currency: EUR", "Description | Qty | Unit Price | Amount", "Precision spindle | 2 | EUR 500.00 | EUR 1,000.00",
                        "Sub-total: EUR 1,000.00", "Discount: EUR 100.00", "Taxable Amount: EUR 900.00",
                        "VAT Rate: 20%", "VAT Amount: EUR 180.00", "Shipping Fee: EUR 30.00", "Total Due: EUR 1,110.00",
                        "Payment Details", "Bank: Example European Bank", "Account: DE02120300000000202051", "Notes: synthetic test"));
                byte[] usd = invoicePdfLines(List.of(
                        "Vendor: Pacific Data Inc", "Vendor Address: 100 Market Street", "San Francisco CA 94105",
                        "Bill To: City Library", "Buyer Address: 10 Bay Road", "Invoice #: PDI-2026-99",
                        "Invoice Date: 01/14/2026", "Due Date: 02/13/2026", "Currency: USD",
                        "Item Description       Qty       Unit Price       Line Total", "Cloud service plan       2       750.00       1,500.00",
                        "Net Amount: USD 1,500.00", "Discount: USD 50.00", "Taxable Value: USD 1,450.00",
                        "IGST Rate: 18%", "IGST Amount: USD 261.00", "Delivery Fee: USD 20.00", "Invoice Total: USD 1,731.00"));
                byte[] gbp = invoicePdfLines(List.of(
                        "Seller: Harbor Books Ltd", "Invoice No: HB-443", "Invoice Date: 2026-03-04", "Currency: GBP",
                        "Item | Quantity | Price | Total", "Annual reference set | 4 | GBP 50.00 | GBP 200.00",
                        "Subtotal: GBP 200.00", "Sales Tax Rate: 5%", "Tax Amount: GBP 10.00", "Grand Total: GBP 210.00"));
                byte[] cad = invoicePdfLines(List.of(
                        "Supplier: Maple Systems", "Invoice No: MS-207", "Date of Invoice: 21 April 2026", "Currency: CAD",
                        "Description | Qty | Unit Price | Amount", "Network adapter | 5 | CAD 100.00 | CAD 500.00",
                        "Sub Total: CAD 500.00", "Discount: CAD 25.00", "Taxable Value: CAD 475.00",
                        "HST Rate: 13%", "HST Amount: CAD 61.75", "Grand Total: CAD 536.75"));
                byte[] wrapped = invoicePdfLines(List.of(
                        "Vendor:", "Blue Harbor Services", "Invoice No:", "BHS-16", "Date of Invoice: 2026-05-09",
                        "Currency: EUR", "Description | Qty | Rate | Amount", "Consulting support | 1 | EUR 300.00 | EUR 300.00",
                        "Sub Total:", "EUR 300.00", "Tax Rate: 8%", "Total Tax: EUR 24.00", "Grand Total: EUR 324.00"));
                Invoice first = uploadAndWait(api, "meridian.pdf", euro);
                Invoice second = uploadAndWait(api, "pacific.pdf", usd);
                Invoice third = uploadAndWait(api, "harbor-books.pdf", gbp);
                Invoice fourth = uploadAndWait(api, "maple-systems.pdf", cad);
                Invoice fifth = uploadAndWait(api, "blue-harbor.pdf", wrapped);
                assertInvoiceFallback(first, "Meridian Works GmbH", "MW-26-014", "EUR", "180.00", "1110.00", "Precision spindle");
                assertInvoiceFallback(second, "Pacific Data Inc", "PDI-2026-99", "USD", "261.00", "1731.00", "Cloud service plan");
                assertInvoiceFallback(third, "Harbor Books Ltd", "HB-443", "GBP", "10.00", "210.00", "Annual reference set");
                assertInvoiceFallback(fourth, "Maple Systems", "MS-207", "CAD", "61.75", "536.75", "Network adapter");
                assertInvoiceFallback(fifth, "Blue Harbor Services", "BHS-16", "EUR", "24.00", "324.00", "Consulting support");
                assertEquals("900.00", first.calculations.taxableValue);
                assertEquals("261.00", second.calculations.taxAmount);
                for (Invoice processed : List.of(first, second, third, fourth, fifth))
                    assertEquals("READY", processed.status, checkSummary(processed));
                assertTrue(geminiCalls.get() >= 20, "Each unavailable Gemini request is retried up to three times before fallback.");
                assertEquals(5, db.all().size(), "Five distinct invoices persist as separate records.");
                for (Invoice saved : List.of(first, second, third, fourth, fifth)) assertTrue(Files.exists(uploads.resolve(saved.storedFileName)));
                for (Invoice saved : List.of(first, second, third, fourth, fifth)) {
                    Invoice apiInvoice = JSON.readValue(api.get("/api/invoices/" + saved.id).body(), Invoice.class);
                    assertEquals("PDFBOX_LOCAL_FALLBACK", apiInvoice.evidence.get("vendorName").method);
                    assertTrue(apiInvoice.evidence.get("vendorName").sourceVerified);
                    assertTrue(apiInvoice.evidence.get("vendorName").sourcePage > 0);
                    try (PDDocument original = Loader.loadPDF(Files.readAllBytes(uploads.resolve(saved.storedFileName)))) {
                        String originalText = new PDFTextStripper().getText(original);
                        assertTrue(foldPdfText(originalText).contains(foldPdfText(apiInvoice.evidence.get("vendorName").sourceText)),
                                "Persisted quote must occur in the original PDF text after line-ending/whitespace normalization. vendor=" + apiInvoice.vendorName + " quote=[" + apiInvoice.evidence.get("vendorName").sourceText + "] original=[" + originalText + "]");
                        assertTrue(apiInvoice.evidence.get("vendorName").sourcePage <= original.getNumberOfPages());
                    }
                    assertTrue(apiInvoice.extractionMessage.contains("Gemini extraction failed"));
                }
            }
        } finally { unavailable.stop(0); }
    }

    private static Invoice uploadAndWait(RunningApi api, String name, byte[] pdf) throws Exception {
        HttpResponse<String> accepted = api.upload(name, pdf);
        assertEquals(202, accepted.statusCode(), accepted.body());
        return awaitCompletion(api, JSON.readTree(accepted.body()).path("id").asLong());
    }

    private static void assertInvoiceFallback(Invoice invoice, String vendor, String number, String currency,
                                              String tax, String total, String description) {
        assertEquals(vendor, invoice.vendorName); assertEquals(number, invoice.invoiceNumber);
        assertEquals(currency, invoice.currency); assertEquals(total, invoice.grandTotal);
        assertEquals(1, invoice.lineItems.size()); assertEquals(description, invoice.lineItems.getFirst().description);
        assertEquals("PDFBOX_LOCAL_FALLBACK", invoice.evidence.get("vendorName").method);
        assertTrue(invoice.evidence.get("vendorName").sourceVerified);
        assertTrue(invoice.evidence.get("grandTotal").sourceVerified);
        assertEquals(tax, invoice.calculations.taxAmount);
    }

    private static String checkSummary(Invoice invoice) {
        return invoice.verification.checks.stream().map(c -> c.code + "=" + c.passed + ":" + c.message).toList().toString();
    }

    private static String foldPdfText(String text) { return text == null ? "" : text.replaceAll("\\s+", " ").trim(); }

    @Test void uploadRetryDuplicateEditOriginalAndGeneratedReportUseTheSameDatabaseRecord() throws Exception {
        Path uploads = Files.createDirectory(temp.resolve("uploads"));
        Database db = new Database(temp.resolve("workflow.db").toString());
        AtomicInteger extractionCalls = new AtomicInteger();
        GeminiExtractor extractor = new GeminiExtractor(AppConfig.loadFrom(List.of(), Map.of())) {
            @Override public Result extractPdf(byte[] bytes, List<String> pages) {
                if (extractionCalls.incrementAndGet() == 1) return new Result(new Invoice(), "Gemini service returned HTTP 503.", false);
                Invoice invoice = new Invoice(); invoice.vendorName = "Demo Office Supplies"; invoice.invoiceNumber = "DEMO-1";
                invoice.invoiceDate = "2026-12-01"; invoice.currency = "USD"; invoice.subtotal = "100.00";
                invoice.taxRate = "10"; invoice.tax = "10.00"; invoice.grandTotal = "110.00";
                Invoice.LineItem line = new Invoice.LineItem(); line.description = "Paper reams"; line.quantity = "2"; line.unitPrice = "50.00"; line.amount = "100.00";
                line.evidence.put("description", evidence("Paper reams")); invoice.lineItems.add(line);
                invoice.evidence.put("vendorName", evidence("Demo Office Supplies"));
                return new Result(invoice, "Gemini extracted the synthetic test invoice.", true);
            }
        };

        try (RunningApi api = new RunningApi(db, uploads, extractor)) {
            assertEquals(200, api.get("/api/health").statusCode());
            byte[] firstPdf = invoicePdf("Demo Office Supplies invoice DEMO-1");
            JsonNode accepted = JSON.readTree(api.upload("demo.pdf", firstPdf).body());
            long id = accepted.path("id").asLong();
            Invoice failed = awaitCompletion(api, id);
            assertEquals("EXTRACTION_FAILED", failed.status);
            assertTrue(failed.extractionFailed);
            assertNull(failed.vendorName);

            JsonNode retry = JSON.readTree(api.post("/api/invoices/" + id + "/retry-extraction").body());
            assertEquals(id, retry.path("id").asLong());
            Invoice recovered = awaitCompletion(api, id);
            assertFalse(recovered.extractionFailed);
            assertEquals("Demo Office Supplies", recovered.vendorName);
            assertEquals("DEMO-1", recovered.invoiceNumber);
            assertTrue(recovered.evidence.containsKey("vendorName"), "Copying extracted fields must retain evidence");
            assertEquals(1, db.all().size());

            HttpResponse<String> duplicate = api.upload("demo-copy.pdf", firstPdf);
            assertEquals(200, duplicate.statusCode());
            assertEquals(id, JSON.readTree(duplicate.body()).path("id").asLong());
            assertTrue(JSON.readTree(duplicate.body()).path("exactDocumentDuplicate").asBoolean());
            assertEquals(2, extractionCalls.get(), "The retry reuses the same record and exact reupload does not invoke Gemini.");

            HttpResponse<byte[]> original = api.getBytes("/uploads/" + recovered.storedFileName);
            assertEquals(200, original.statusCode());
            assertArrayEquals(firstPdf, original.body());

            recovered.buyerName = "Edited Demo Buyer";
            HttpResponse<String> saved = api.put("/api/invoices/" + id, JSON.writeValueAsString(recovered));
            assertEquals(200, saved.statusCode());
            assertEquals("Edited Demo Buyer", JSON.readTree(api.get("/api/invoices/" + id).body()).path("buyerName").asText());

            HttpResponse<byte[]> report = api.getBytes("/api/invoices/" + id + "/audit-report");
            assertEquals(200, report.statusCode());
            assertFalse(java.util.Arrays.equals(original.body(), report.body()), "Audit report and original invoice must be different files");
            assertTrue(report.headers().firstValue("content-type").orElse("").contains("application/pdf"));
            assertTrue(report.headers().firstValue("content-disposition").orElse("").contains("invoice-audit-DEMO-1.pdf"));
            try (PDDocument pdf = Loader.loadPDF(report.body())) {
                String text = new PDFTextStripper().getText(pdf);
                for (String value : new String[]{"INVOICE AUDIT REPORT", "Demo Office Supplies", "Edited Demo Buyer", "DEMO-1", "Paper reams", "Source evidence", "Java validation results", "Final status"})
                    assertTrue(text.contains(value), "Generated report should contain " + value);
            }

            JsonNode deleted = JSON.readTree(api.delete("/api/invoices/" + id).body());
            assertTrue(deleted.path("deleted").asBoolean());
            assertTrue(deleted.path("fileDeleted").asBoolean());
            assertTrue(db.all().isEmpty());
            assertEquals(404, api.get("/uploads/" + recovered.storedFileName).statusCode());
        }
    }

    private static Invoice awaitCompletion(RunningApi api, long id) throws Exception {
        for (int attempt = 0; attempt < 100; attempt++) {
            HttpResponse<String> response = api.get("/api/invoices/" + id);
            assertEquals(200, response.statusCode());
            Invoice invoice = JSON.readValue(response.body(), Invoice.class);
            if (!"PROCESSING".equals(invoice.status)) return invoice;
            Thread.sleep(50);
        }
        fail("Invoice worker did not finish promptly.");
        return null;
    }

    private static Invoice.Evidence evidence(String text) {
        Invoice.Evidence evidence = new Invoice.Evidence(); evidence.sourceText = text; evidence.sourcePage = 1;
        evidence.confidence = "high"; return evidence;
    }

    private static byte[] invoicePdf(String text) throws Exception {
        return invoicePdfLines(List.of(text));
    }

    private static byte[] invoicePdfLines(List<String> lines) throws Exception {
        try (PDDocument pdf = new PDDocument(); ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            try (PDPageContentStream stream = new PDPageContentStream(pdf, pdf.getPage(0))) {
                stream.beginText(); stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                stream.newLineAtOffset(40, 760);
                for (String line : lines) { stream.showText(line); stream.newLineAtOffset(0, -20); }
                stream.endText();
            }
            pdf.save(output); return output.toByteArray();
        }
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app; private final int port;
        private final HttpClient client = HttpClient.newHttpClient();
        RunningApi(Database db, Path uploads, GeminiExtractor extractor) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Main.createApp(db, uploads, extractor); app.start(port);
        }
        HttpResponse<String> get(String path) throws Exception { return client.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString()); }
        HttpResponse<byte[]> getBytes(String path) throws Exception { return client.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray()); }
        HttpResponse<String> post(String path) throws Exception { return client.send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString()); }
        HttpResponse<String> put(String path, String body) throws Exception {
            return client.send(HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
        }
        HttpResponse<String> delete(String path) throws Exception { return client.send(HttpRequest.newBuilder(uri(path)).DELETE().build(), HttpResponse.BodyHandlers.ofString()); }
        HttpResponse<String> upload(String filename, byte[] pdf) throws Exception {
            String boundary = "invoice-test-" + UUID.randomUUID(); ByteArrayOutputStream body = new ByteArrayOutputStream();
            body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + filename + "\"\r\nContent-Type: application/pdf\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(pdf); body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            HttpRequest request = HttpRequest.newBuilder(uri("/api/invoices/upload")).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build();
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }
        private URI uri(String path) { return URI.create("http://127.0.0.1:" + port + path); }
        @Override public void close() { app.stop(); }
    }
}
