package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.ByteArrayOutputStream;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class SavedInvoiceEvidenceRefreshTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test void existingSilverlineId17RegeneratesAndPersistsInvoiceEvidenceFromSavedPdf() throws Exception {
        Path uploads = Files.createDirectory(temp.resolve("uploads"));
        String storedName = "silverline-original.pdf";
        List<String> lines = List.of(
                "SILVERLINE OFFICE SYSTEMS", "Plot 18, Tech Park Road, Madhapur", "Hyderabad, Telangana 500081, India",
                "TAX INVOICE", "Invoice number", "SL-2026-0221", "Invoice date", "12 December 2026", "Due date", "27 December 2026",
                "Currency", "INR (?)", "BILL TO", "Orchid Learning Technologies Pvt. Ltd.",
                "4th Floor, Lakeview Towers, Kondapur", "Hyderabad, Telangana 500084", "Payment terms", "Net 15 days",
                "ITEM DETAILS", "# Description HSN/SAC Qty Unit price Amount",
                "1 Ergonomic office chair 940130 4 ? 7,500.00 ? 30,000.00", "2 27-inch LED monitor 852852 2 ? 12,000.00 ? 24,000.00",
                "3 Wireless keyboard and mouse combo 847160 5 ? 1,200.00 ? 6,000.00", "Subtotal ? 60,000.00", "Discount ? 2,000.00",
                "Taxable value ? 58,000.00", "CGST @ 9% ? 5,220.00", "SGST @ 9% ? 5,220.00", "Grand total ? 68,440.00",
                "Bank / payment details", "Beneficiary: Silverline Office Systems", "Bank: Example National Bank",
                "Account number: 123456789012", "IFSC: EXNB0000123", "Payment reference: SL-2026-0221", "For SILVERLINE OFFICE SYSTEMS");
        byte[] originalPdf = createPdf(lines);
        Files.write(uploads.resolve(storedName), originalPdf);
        String extractedPage = Main.readPdfPages(originalPdf).getFirst().replaceAll("\\R", "\n");
        assertTrue(extractedPage.contains("SILVERLINE OFFICE SYSTEMS\nPlot 18, Tech Park Road, Madhapur"), extractedPage);
        assertTrue(extractedPage.contains("Invoice number\nSL-2026-0221"));
        assertTrue(extractedPage.contains("BILL TO\nOrchid Learning Technologies Pvt. Ltd."));
        assertTrue(extractedPage.contains("Bank / payment details\nBeneficiary: Silverline Office Systems"));
        Database db = new Database(temp.resolve("saved-invoices.db").toString());
        for (int n = 0; n < 16; n++) db.insert(new Invoice());
        Invoice saved = silverline(storedName, lines);
        assertEquals(17, db.insert(saved));
        assertTrue(saved.evidence.isEmpty());
        assertEquals(15, lineEvidenceCount(saved));

        Invoice response;
        try (RunningApi api = new RunningApi(db, uploads)) {
            HttpResponse<String> http = api.get("/api/invoices/17");
            assertEquals(200, http.statusCode());
            response = JSON.readValue(http.body(), Invoice.class);
        }
        Invoice persisted = db.get(17).orElseThrow();
        assertEquals("SILVERLINE OFFICE SYSTEMS", persisted.vendorName);
        assertEquals("SL-2026-0221", persisted.invoiceNumber);
        assertEquals("60000.00", persisted.subtotal);
        assertEquals("2000.00", persisted.discount);
        assertEquals("58000.00", persisted.taxableValue);
        assertNull(persisted.tax);
        assertEquals("5220.00", persisted.cgst);
        assertEquals("5220.00", persisted.sgst);
        assertEquals("68440.00", persisted.grandTotal);
        assertEquals("10440.00", persisted.calculations.taxAmount);
        assertEquals("68440.00", persisted.calculations.grandTotal);
        assertEquals(15, lineEvidenceCount(persisted));
        assertLinked(persisted, "vendorName", persisted.vendorName, 1, "SILVERLINE OFFICE SYSTEMS");
        assertLinked(persisted, "vendorAddress", persisted.vendorAddress, 1, "Plot 18, Tech Park Road, Madhapur\nHyderabad, Telangana 500081, India");
        assertLinked(persisted, "buyerName", persisted.buyerName, 1, "BILL TO\nOrchid Learning Technologies Pvt. Ltd.");
        assertLinked(persisted, "buyerAddress", persisted.buyerAddress, 1, "BILL TO\nOrchid Learning Technologies Pvt. Ltd.\n4th Floor, Lakeview Towers, Kondapur\nHyderabad, Telangana 500084");
        assertLinked(persisted, "invoiceNumber", persisted.invoiceNumber, 1, "Invoice number\nSL-2026-0221");
        assertLinked(persisted, "paymentDetails", persisted.paymentDetails, 1, "Bank / payment details\nBeneficiary: Silverline Office Systems\nBank: Example National Bank\nAccount number: 123456789012\nIFSC: EXNB0000123\nPayment reference: SL-2026-0221");
        assertLinked(persisted, "invoiceDate", persisted.invoiceDate, 1, "Invoice date\n12 December 2026");
        assertLinked(persisted, "dueDate", persisted.dueDate, 1, "Due date\n27 December 2026");
        assertLinked(persisted, "subtotal", persisted.subtotal, 1, "Subtotal ? 60,000.00");
        assertLinked(persisted, "cgst", persisted.cgst, 1, "CGST @ 9% ? 5,220.00");
        assertLinked(persisted, "sgst", persisted.sgst, 1, "SGST @ 9% ? 5,220.00");
        assertLinked(persisted, "grandTotal", persisted.grandTotal, 1, "Grand total ? 68,440.00");
        assertEquals("READY", response.status, response.verification == null ? "verification missing"
                : response.verification.checks.stream().map(check -> check.code + ": " + check.message).toList().toString());
    }

    private static Invoice silverline(String storedName, List<String> lines) {
        Invoice i = new Invoice(); i.originalFileName="test_invoice_silverline_2026_221.pdf";
        i.storedFileName=storedName; i.mimeType="application/pdf"; i.status="EXTRACTION_INCOMPLETE";
        i.vendorName="SILVERLINE OFFICE SYSTEMS"; i.buyerName="Orchid Learning Technologies Pvt. Ltd.";
        i.vendorAddress="Plot 18, Tech Park Road, Madhapur\nHyderabad, Telangana 500081, India";
        i.buyerAddress="4th Floor, Lakeview Towers, Kondapur\nHyderabad, Telangana 500084";
        i.paymentDetails="Beneficiary: Silverline Office Systems\nBank: Example National Bank\nAccount number: 123456789012\nIFSC: EXNB0000123\nPayment reference: SL-2026-0221";
        i.invoiceNumber="SL-2026-0221"; i.invoiceDate="2026-12-12"; i.dueDate="2026-12-27";
        i.currency="INR"; i.subtotal="60000.00"; i.discount="2000.00"; i.taxableValue="58000.00";
        i.cgst="5220.00"; i.sgst="5220.00"; i.grandTotal="68440.00"; i.evidence.clear();
        i.lineItems=new ArrayList<>();
        addLine(i,"Ergonomic office chair","940130","4","7500.00","30000.00",lines.get(20));
        addLine(i,"27-inch LED monitor","852852","2","12000.00","24000.00",lines.get(21));
        addLine(i,"Wireless keyboard and mouse combo","847160","5","1200.00","6000.00",lines.get(22));
        return i;
    }

    private static void addLine(Invoice invoice,String description,String hsn,String qty,String price,String amount,String quote) {
        Invoice.LineItem line=new Invoice.LineItem(); line.description=description; line.hsnSac=hsn; line.quantity=qty; line.unitPrice=price; line.amount=amount;
        line.evidence.put("description", evidence(description,quote)); line.evidence.put("hsnSac", evidence(hsn,quote));
        line.evidence.put("quantity", evidence(qty,quote)); line.evidence.put("unitPrice", evidence(price,quote)); line.evidence.put("amount", evidence(amount,quote));
        invoice.lineItems.add(line);
    }

    private static Invoice.Evidence evidence(String value,String quote) {
        Invoice.Evidence e=new Invoice.Evidence(); e.sourcePage=1; e.sourceText=quote; e.confidence="high";
        e.method="PDF_TEXT"; e.sourceVerified=true; e.verifiedValue=value; return e;
    }
    private static int lineEvidenceCount(Invoice i) { return i.lineItems.stream().mapToInt(line->line.evidence.size()).sum(); }
    private static void assertLinked(Invoice i,String field,String value,int page,String quote) {
        Invoice.Evidence e=i.evidence.get(field); assertNotNull(e,field); assertEquals(page,e.sourcePage);
        assertEquals(quote,e.sourceText); assertTrue(Verifier.evidenceValid(e,value),field);
    }
    private static byte[] createPdf(List<String> lines) throws Exception {
        try(PDDocument d=new PDDocument();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            PDPage page=new PDPage();d.addPage(page);
            try(PDPageContentStream c=new PDPageContentStream(d,page)) {
                c.beginText();c.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA),11);c.newLineAtOffset(45,750);
                for(String line:lines){c.showText(line);c.newLineAtOffset(0,-18);}c.endText();
            }
            d.save(out);return out.toByteArray();
        }
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app; private final int port;
        RunningApi(Database db, Path uploads) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Main.createApp(db, uploads, new GeminiExtractor(AppConfig.loadFrom(List.of(), Map.of())));
            app.start(port);
        }
        HttpResponse<String> get(String path) throws Exception {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        @Override public void close() { app.stop(); }
    }
}
