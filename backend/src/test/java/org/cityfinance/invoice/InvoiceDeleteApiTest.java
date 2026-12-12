package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class InvoiceDeleteApiTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    @Test void deleteEndpointRemovesRecordAndExclusivelyOwnedPdfAndReturns404Afterward() throws Exception {
        Path uploads = Files.createDirectory(temp.resolve("uploads"));
        Database db = new Database(temp.resolve("delete-api.db").toString());
        Invoice invoice = new Invoice(); invoice.vendorName = "Example Vendor"; invoice.invoiceNumber = "EX-24";
        invoice.storedFileName = "invoice.pdf"; invoice.status = "REVIEW"; db.insert(invoice);
        Path pdf = uploads.resolve(invoice.storedFileName); Files.writeString(pdf, "original pdf bytes");

        try (RunningApi api = new RunningApi(db, uploads)) {
            HttpResponse<String> response = api.delete("/invoices/" + invoice.id);
            assertEquals(200, response.statusCode());
            assertTrue(json.readTree(response.body()).path("deleted").asBoolean());
            assertTrue(json.readTree(response.body()).path("fileDeleted").asBoolean());
            assertFalse(Files.exists(pdf));
            assertTrue(db.get(invoice.id).isEmpty());
            assertEquals(404, api.delete("/invoices/" + invoice.id).statusCode());
            assertEquals(400, api.delete("/invoices/invalid").statusCode());
        }
    }

    @Test void deleteEndpointRefusesAnInvoiceWhileItIsProcessing() throws Exception {
        Path uploads = Files.createDirectory(temp.resolve("processing-uploads"));
        Database db = new Database(temp.resolve("processing-api.db").toString());
        Invoice invoice = new Invoice(); invoice.vendorName = "Example Vendor"; invoice.invoiceNumber = "EX-25"; invoice.status = "PROCESSING"; db.insert(invoice);
        try (RunningApi api = new RunningApi(db, uploads)) {
            HttpResponse<String> response = api.delete("/invoices/" + invoice.id);
            assertEquals(409, response.statusCode());
            assertTrue(db.get(invoice.id).isPresent());
        }
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app;
        private final int port;
        RunningApi(Database db, Path uploads) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Javalin.create();
            app.delete("/invoices/{id}", ctx -> Main.deleteInvoice(ctx, db, uploads));
            app.start(port);
        }
        HttpResponse<String> delete(String path) throws Exception {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).DELETE().build(), HttpResponse.BodyHandlers.ofString());
        }
        @Override public void close() { app.stop(); }
    }
}
