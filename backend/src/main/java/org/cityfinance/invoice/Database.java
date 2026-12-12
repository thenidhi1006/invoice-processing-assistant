package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.*;
import java.util.*;

public class Database {
    public record DeleteResult(Invoice invoice, boolean processing, boolean pdfExclusive) {}

    private final String url;
    private final ObjectMapper mapper = new ObjectMapper();

    public Database(String file) throws Exception {
        Path path = Path.of(file).toAbsolutePath();
        Files.createDirectories(path.getParent());
        url = "jdbc:sqlite:" + path;
        try (Connection connection = connect(); Statement statement = connection.createStatement()) {
            statement.execute("PRAGMA journal_mode=WAL");
            statement.execute("CREATE TABLE IF NOT EXISTS invoices (id INTEGER PRIMARY KEY AUTOINCREMENT, payload TEXT NOT NULL, created_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP)");
        }
    }

    private Connection connect() throws SQLException { return DriverManager.getConnection(url); }

    public synchronized long insert(Invoice invoice) throws Exception {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement("INSERT INTO invoices(payload) VALUES(?)", Statement.RETURN_GENERATED_KEYS)) {
                statement.setString(1, mapper.writeValueAsString(invoice));
                statement.executeUpdate();
                try (ResultSet keys = statement.getGeneratedKeys()) {
                    invoice.id = keys.next() ? keys.getLong(1) : 0;
                }
            }
            updatePayload(connection, invoice.id, invoice);
            connection.commit();
            return invoice.id;
        }
    }

    private void updatePayload(Connection connection, long id, Invoice invoice) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("UPDATE invoices SET payload=? WHERE id=?")) {
            statement.setString(1, mapper.writeValueAsString(invoice));
            statement.setLong(2, id);
            statement.executeUpdate();
        }
    }

    public synchronized void update(Invoice invoice) throws Exception {
        try (Connection connection = connect()) { updatePayload(connection, invoice.id, invoice); }
    }

    public synchronized Optional<Invoice> get(long id) throws Exception {
        try (Connection connection = connect()) { return get(connection, id); }
    }

    private Optional<Invoice> get(Connection connection, long id) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement("SELECT payload,id,created_at FROM invoices WHERE id=?")) {
            statement.setLong(1, id);
            try (ResultSet result = statement.executeQuery()) { return result.next() ? Optional.of(read(result)) : Optional.empty(); }
        }
    }

    public synchronized Optional<Invoice> findByDocumentSha256(String sha256) throws Exception {
        if (sha256 == null || sha256.isBlank()) return Optional.empty();
        for (Invoice invoice : all()) if (sha256.equalsIgnoreCase(invoice.documentSha256)) return Optional.of(invoice);
        return Optional.empty();
    }

    public synchronized List<Invoice> all() throws Exception {
        try (Connection connection = connect()) { return all(connection); }
    }

    private List<Invoice> all(Connection connection) throws Exception {
        List<Invoice> invoices = new ArrayList<>();
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery("SELECT payload,id,created_at FROM invoices ORDER BY id DESC")) {
            while (result.next()) invoices.add(read(result));
        }
        return invoices;
    }

    public synchronized boolean duplicate(Invoice invoice, long exceptId) throws Exception {
        if (!Verifier.present(invoice.vendorName) || !Verifier.present(invoice.invoiceNumber)) return false;
        for (Invoice existing : all()) if (sameIdentity(invoice, existing, exceptId)) return true;
        return false;
    }

    private boolean sameIdentity(Invoice invoice, Invoice existing, long exceptId) {
        return Verifier.present(invoice.vendorName) && Verifier.present(invoice.invoiceNumber)
                && Verifier.present(existing.vendorName) && Verifier.present(existing.invoiceNumber)
                && existing.id != exceptId && Verifier.normalized(existing.vendorName).equals(Verifier.normalized(invoice.vendorName))
                && Verifier.normalized(existing.invoiceNumber).equals(Verifier.normalized(invoice.invoiceNumber));
    }

    /** Deletes one invoice and re-evaluates duplicate advisories in a single SQLite transaction. */
    public synchronized DeleteResult delete(long id) throws Exception {
        try (Connection connection = connect()) {
            connection.setAutoCommit(false);
            try {
                Optional<Invoice> selected = get(connection, id);
                if (selected.isEmpty()) { connection.rollback(); return new DeleteResult(null, false, false); }
                Invoice deleted = selected.get();
                if ("PROCESSING".equals(deleted.status)) { connection.rollback(); return new DeleteResult(deleted, true, false); }
                try (PreparedStatement statement = connection.prepareStatement("DELETE FROM invoices WHERE id=?")) {
                    statement.setLong(1, id);
                    if (statement.executeUpdate() != 1) { connection.rollback(); return new DeleteResult(null, false, false); }
                }

                List<Invoice> remaining = all(connection);
                boolean fileExclusive = Verifier.present(deleted.storedFileName)
                        && remaining.stream().noneMatch(item -> Objects.equals(item.storedFileName, deleted.storedFileName));
                for (Invoice invoice : remaining) {
                    boolean isDuplicate = remaining.stream().anyMatch(other -> sameIdentity(invoice, other, invoice.id));
                    invoice.verification = Verifier.verify(invoice, isDuplicate);
                    boolean duplicate = invoice.verification.checks.stream().anyMatch(check -> "duplicate".equals(check.code) && !check.passed);
                    invoice.status = invoice.extractionFailed ? "EXTRACTION_FAILED" : duplicate ? "DUPLICATE"
                            : Verifier.present(invoice.vendorName) && Verifier.present(invoice.invoiceNumber)
                                && Verifier.present(invoice.invoiceDate) && Verifier.present(invoice.currency)
                                && Verifier.present(invoice.subtotal) && Verifier.present(invoice.tax) && Verifier.present(invoice.grandTotal)
                                ? Verifier.status(invoice.verification) : "EXTRACTION_INCOMPLETE";
                    updatePayload(connection, invoice.id, invoice);
                }
                connection.commit();
                return new DeleteResult(deleted, false, fileExclusive);
            } catch (Exception error) {
                connection.rollback();
                throw error;
            }
        }
    }

    private Invoice read(ResultSet result) throws Exception {
        Invoice invoice = mapper.readValue(result.getString("payload"), Invoice.class);
        invoice.id = result.getLong("id");
        invoice.createdAt = result.getString("created_at");
        return invoice;
    }
}
