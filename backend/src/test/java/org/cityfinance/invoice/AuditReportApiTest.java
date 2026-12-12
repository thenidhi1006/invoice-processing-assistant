package org.cityfinance.invoice;

import io.javalin.Javalin;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.util.LinkedHashMap;

import static org.junit.jupiter.api.Assertions.*;

class AuditReportApiTest {
    @TempDir Path temp;

    @Test void reportUsesSavedInvoiceDataAndRendersAllSectionsAcrossPages() throws Exception {
        Database db = new Database(temp.resolve("audit.db").toString());
        Invoice invoice = new Invoice();
        invoice.status = "DUPLICATE"; invoice.vendorName = "Northstar Office Supplies";
        invoice.invoiceNumber = "NS-2026-1048"; invoice.invoiceDate = "2026-12-08"; invoice.dueDate = "2027-01-07";
        invoice.currency = "USD"; invoice.subtotal = "500.00"; invoice.taxRate = "8.25"; invoice.tax = "41.25";
        invoice.shipping = "18.00"; invoice.grandTotal = "559.25"; invoice.paymentDetails = "ACH transfer, net 30";
        invoice.buyerName = "City Finance Department"; invoice.vendorGstin = "29ABCDE1234F1Z5";
        invoice.lineItems.add(line("Paper", "2", "250.00", "500.00"));
        invoice.evidence = new LinkedHashMap<>();
        invoice.evidence.put("invoiceNumber", evidence("Invoice Number: NS-2026-1048", 1));
        for (int i = 0; i < 45; i++) invoice.evidence.put("field" + i, evidence("Source evidence quote " + i + " supporting a printed amount and invoice detail.", i % 2 + 1));
        invoice.verification = Verifier.verify(invoice, true);
        invoice.calculations = new Invoice.Calculations(); invoice.calculations.lineSubtotal = "500.00";
        invoice.calculations.taxableValue = "500.00"; invoice.calculations.taxAmount = "41.25"; invoice.calculations.grandTotal = "559.25";
        db.insert(invoice);

        try (RunningApi api = new RunningApi(db)) {
            HttpResponse<byte[]> response = api.get("/api/invoices/" + invoice.id + "/audit-report");
            assertEquals(200, response.statusCode());
            assertTrue(response.headers().firstValue("content-type").orElse("").contains("application/pdf"));
            assertTrue(response.headers().firstValue("content-disposition").orElse("").contains("NS-2026-1048"));
            try (var pdf = Loader.loadPDF(response.body())) {
                assertTrue(pdf.getNumberOfPages() >= 2, "Long evidence should paginate across multiple PDF pages.");
                String text = new PDFTextStripper().getText(pdf);
                for (String required : new String[]{"INVOICE AUDIT REPORT", "Northstar Office Supplies", "NS-2026-1048",
                        "2026-12-08", "2027-01-07", "Payment information", "ACH transfer, net 30", "Paper",
                        "500.00", "Source evidence", "Page 1", "Java validation results", "duplicate",
                        "DUPLICATE", "advisory review"}) assertTrue(text.contains(required), "Report should include: " + required);
                assertTrue(text.contains("Not extracted"), "Absent optional fields should be labeled without inventing values.");
                assertTrue(text.contains("Page 1 of"), "Report pages should have page numbers.");
            }
            assertEquals(404, api.get("/api/invoices/999999/audit-report").statusCode());
        }
    }

    private static Invoice.LineItem line(String description, String quantity, String price, String amount) {
        Invoice.LineItem line = new Invoice.LineItem(); line.description = description;
        line.quantity = quantity; line.unitPrice = price; line.amount = amount; return line;
    }
    private static Invoice.Evidence evidence(String quote, int page) {
        Invoice.Evidence evidence = new Invoice.Evidence(); evidence.sourcePage = page;
        evidence.sourceText = quote; evidence.confidence = "high"; evidence.sourceVerified = true; return evidence;
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app;
        private final int port;
        RunningApi(Database db) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Javalin.create(); app.get("/api/invoices/{id}/audit-report", ctx -> Main.auditReport(ctx, db)); app.start(port);
        }
        HttpResponse<byte[]> get(String path) throws Exception {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        }
        @Override public void close() { app.stop(); }
    }
}
