package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class InvoiceMessageApiTest {
    @TempDir Path temp;
    private final ObjectMapper json = new ObjectMapper();

    @Test void refreshingSingleInvoiceAndListRepairsPersistedPreparationMessage() throws Exception {
        Database db = new Database(temp.resolve("stale-progress.db").toString());
        Invoice stale = new Invoice(); stale.status = "READY";
        stale.extractionMessage = "Preparing the review page and source links.";
        db.insert(stale);

        try (RunningApi api = new RunningApi(db)) {
            JsonNode single = json.readTree(api.get("/api/invoices/" + stale.id).body());
            JsonNode list = json.readTree(api.get("/api/invoices").body());
            JsonNode refreshed = json.readTree(api.get("/api/invoices/" + stale.id).body());
            assertTrue(single.get("extractionMessage").isNull());
            assertTrue(list.get(0).get("extractionMessage").isNull());
            assertTrue(refreshed.get("extractionMessage").isNull(), "The next review refresh must not restore the old progress message.");
            assertNull(db.get(stale.id).orElseThrow().extractionMessage);
        }
    }

    @Test void refreshPreservesRealGeminiResultAndActivePreparationProgress() throws Exception {
        Database db = new Database(temp.resolve("real-progress.db").toString());
        Invoice active = new Invoice(); active.status = "PROCESSING";
        active.processingStage = "PREPARING_REVIEW_RESULTS";
        active.extractionMessage = "Preparing the review page and source links.";
        db.insert(active);
        try (RunningApi api = new RunningApi(db)) {
            JsonNode response = json.readTree(api.get("/api/invoices/" + active.id).body());
            assertEquals("PREPARING_REVIEW_RESULTS", response.path("processingStage").asText());
            assertEquals("Preparing the review page and source links.", response.path("extractionMessage").asText());

            Invoice completed = db.get(active.id).orElseThrow();
            completed.status = "READY"; completed.processingStage = null;
            completed.extractionMessage = "Gemini extracted fields with source evidence.";
            db.update(completed);
            response = json.readTree(api.get("/api/invoices/" + active.id).body());
            assertEquals("Gemini extracted fields with source evidence.", response.path("extractionMessage").asText());
            assertTrue(response.path("processingStage").isNull());
        }
    }

    private static final class RunningApi implements AutoCloseable {
        private final Javalin app;
        private final int port;
        RunningApi(Database db) throws Exception {
            try (ServerSocket socket = new ServerSocket(0)) { port = socket.getLocalPort(); }
            app = Javalin.create();
            app.get("/api/invoices", ctx -> Main.listInvoices(ctx, db));
            app.get("/api/invoices/{id}", ctx -> Main.getInvoice(ctx, db));
            app.start(port);
        }
        HttpResponse<String> get(String path) throws Exception {
            return HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        }
        @Override public void close() { app.stop(); }
    }
}
