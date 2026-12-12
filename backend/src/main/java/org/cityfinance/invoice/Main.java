package org.cityfinance.invoice;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.javalin.Javalin;
import io.javalin.http.UploadedFile;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.*;

/** HTTP entry point for the invoice review application. */
public final class Main {
    private static final Logger LOG = LoggerFactory.getLogger(Main.class);
    private static final ObjectMapper JSON = new ObjectMapper();
    private Main() {}

    public static void main(String[] args) throws Exception {
        AppConfig config = AppConfig.load();
        Database db = new Database(config.get("DB_PATH", "data/invoices.db"));
        Path uploads = config.resolveBackendPath(config.get("UPLOAD_DIR", "uploads"));
        Files.createDirectories(uploads);
        int port = Integer.parseInt(config.get("PORT", "7070"));
        Javalin app = createApp(db, uploads, new GeminiExtractor(config));
        app.start(port);
        Runtime.getRuntime().addShutdownHook(new Thread(app::stop));
    }

    static Javalin createApp(Database db, Path uploads, GeminiExtractor extractor) {
        Javalin app = Javalin.create();
        app.get("/api/health", ctx -> ctx.json(Map.of("status", "ok")));
        app.get("/api/invoices", ctx -> listInvoices(ctx, db, uploads));
        app.post("/api/invoices/upload", ctx -> uploadInvoice(ctx, db, uploads, extractor));
        app.post("/api/invoices/{id}/retry-extraction", ctx -> retryExtraction(ctx, db, uploads, extractor));
        app.get("/api/invoices/{id}", ctx -> getInvoice(ctx, db, uploads));
        app.put("/api/invoices/{id}", ctx -> updateInvoice(ctx, db, uploads));
        app.delete("/api/invoices/{id}", ctx -> deleteInvoice(ctx, db, uploads));
        app.post("/api/invoices/{id}/mark-reviewed", ctx -> markReviewed(ctx, db));
        app.get("/api/invoices/{id}/audit-report", ctx -> auditReport(ctx, db, uploads));
        app.get("/uploads/{name}", ctx -> {
            String name = Path.of(ctx.pathParam("name")).getFileName().toString();
            Path file = uploads.resolve(name).normalize();
            if (!file.startsWith(uploads.normalize()) || !Files.isRegularFile(file)) { ctx.status(404).json(Map.of("error", "File not found.")); return; }
            ctx.contentType(Files.probeContentType(file) == null ? "application/octet-stream" : Files.probeContentType(file));
            ctx.header("Content-Disposition", "inline; filename=\"" + name.replace("\"", "") + "\"");
            ctx.result(Files.newInputStream(file));
        });
        return app;
    }

    static void listInvoices(io.javalin.http.Context ctx, Database db) throws Exception {
        listInvoices(ctx, db, Path.of("uploads"));
    }

    static void listInvoices(io.javalin.http.Context ctx, Database db, Path uploads) throws Exception {
        List<Invoice> result = new ArrayList<>();
        for (Invoice invoice : db.all()) result.add(prepareInvoiceResponse(invoice, db, uploads));
        ctx.json(result);
    }

    static void getInvoice(io.javalin.http.Context ctx, Database db) throws Exception {
        getInvoice(ctx, db, Path.of("uploads"));
    }

    static void getInvoice(io.javalin.http.Context ctx, Database db, Path uploads) throws Exception {
        long id = parseId(ctx);
        if (id < 0) return;
        Optional<Invoice> invoice = db.get(id);
        if (invoice.isEmpty()) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
        ctx.json(prepareInvoiceResponse(invoice.get(), db, uploads));
    }

    private static void uploadInvoice(io.javalin.http.Context ctx, Database db, Path uploads, GeminiExtractor extractor) throws Exception {
        UploadedFile file = ctx.uploadedFile("file");
        if (file == null) { ctx.status(400).json(Map.of("error", "Choose a PDF invoice.")); return; }
        String original = Path.of(file.filename() == null ? "" : file.filename()).getFileName().toString();
        if (!isPdfFilename(original)) {
            ctx.status(400).json(Map.of("error", "Choose a PDF invoice."));
            return;
        }
        String ext = ".pdf";
        byte[] bytes;
        try (var content = file.content()) { bytes = content.readAllBytes(); }
        if (bytes.length == 0) { ctx.status(400).json(Map.of("error", "The selected file is empty.")); return; }
        if (bytes.length > 15 * 1024 * 1024) { ctx.status(413).json(Map.of("error", "File exceeds the 15 MB upload limit.")); return; }
        String mime = "application/pdf";
        if (!matchesFileSignature(ext, bytes)) { ctx.status(400).json(Map.of("error", "The file contents do not match the declared file type.")); return; }
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        String stored = UUID.randomUUID() + ext;
        Invoice invoice = new Invoice(); invoice.originalFileName = original; invoice.storedFileName = stored;
        invoice.mimeType = mime; invoice.documentSha256 = sha; invoice.status = "PROCESSING";
        invoice.processingStage = "READING_DOCUMENT"; invoice.extractionMessage = "Reading the uploaded invoice.";
        synchronized (db) {
            Optional<Invoice> duplicateDoc = db.findByDocumentSha256(sha);
            if (duplicateDoc.isPresent()) {
                Invoice existing = duplicateDoc.get(); existing.exactDocumentDuplicate = true;
                ctx.status(200).json(prepareInvoiceResponse(existing, db, uploads)); return;
            }
            Files.write(uploads.resolve(stored), bytes);
            db.insert(invoice);
        }
        ctx.status(202).json(invoice);
        // Continue the accepted extraction after the response so the browser can poll progress.
        Thread worker = new Thread(() -> processUpload(db, invoice.id, bytes, mime, ext, extractor), "invoice-extraction-" + invoice.id);
        worker.setDaemon(true); worker.start();
    }

    static void processUpload(Database db, long id, byte[] bytes, String mime, String ext, GeminiExtractor extractor) {
        try {
            Invoice invoice = db.get(id).orElse(null); if (invoice == null) return;
            List<String> pages = ext.equals(".pdf") ? readPdfPages(bytes) : List.of();
            advanceStage(invoice, "EXTRACTING_INFORMATION", "Extracting invoice information.", true); db.update(invoice);
            GeminiExtractor.Result extracted = ext.equals(".pdf") ? extractor.extractPdf(bytes, pages) : extractor.extractImage(bytes, mime);
            if (!extracted.success()) {
                if (ext.equals(".pdf") && pages.stream().anyMatch(page -> page != null && !page.isBlank())) {
                    Invoice local = LocalInvoiceParser.parse(pages);
                    GeminiExtractor.verifyEvidence(local, pages, false);
                    if (hasInvoiceValues(local)) {
                        copyData(invoice, local);
                        local.extractionFailed = false;
                        local.extractionMessage = "Gemini extraction failed: " + extracted.message() + " Local PDFBox fallback parsed only labeled text with source quotes. Verify every value; unparsed fields remain missing.";
                        local.verification = Verifier.verify(local, db.duplicate(local, local.id));
                        local.status = requiredFieldsPresent(local) ? Verifier.status(local.verification) : "EXTRACTION_INCOMPLETE";
                        local.processingStage = null;
                        db.update(local);
                        return;
                    }
                    invoice.extractionMessage = "Gemini extraction failed: " + extracted.message() + " PDFBox found searchable text, but the local fallback could not reliably identify invoice fields.";
                } else {
                    invoice.extractionMessage = "Gemini extraction failed: " + extracted.message() + (ext.equals(".pdf") ? " PDFBox found no searchable text; OCR/Gemini is required for this scanned or unreadable PDF." : "");
                }
                invoice.status = "EXTRACTION_FAILED"; invoice.processingStage = null; invoice.extractionFailed = true;
                invoice.verification = Verifier.verify(invoice, false); db.update(invoice); return;
            }
            Invoice result = extracted.invoice() == null ? new Invoice() : extracted.invoice();
            if (ext.equals(".pdf") && pages.stream().anyMatch(page -> page != null && !page.isBlank())) {
                Invoice localSupplement = LocalInvoiceParser.parse(pages);
                GeminiExtractor.verifyEvidence(localSupplement, pages, false);
                mergeMissingLocalFields(result, localSupplement);
            }
            copyData(invoice, result);
            result.extractionMessage = extracted.message();
            result.extractionFailed = false;
            advanceStage(result, "VERIFYING_CALCULATIONS", "Checking calculations.", true);
            boolean duplicate = db.duplicate(result, result.id);
            result.verification = Verifier.verify(result, duplicate);
            result.status = duplicate ? "DUPLICATE" : requiredFieldsPresent(result) ? Verifier.status(result.verification) : "EXTRACTION_INCOMPLETE";
            advanceStage(result, "PREPARING_REVIEW_RESULTS", "Preparing the review page and source links.", true);
            result.processingStage = null;
            db.update(result);
        } catch (Exception error) {
            try { Invoice failed = db.get(id).orElse(null); if (failed != null) { failed.status = "EXTRACTION_FAILED"; failed.processingStage = null; failed.extractionFailed = true; failed.extractionMessage = processingFailureMessage(error); failed.verification = Verifier.verify(failed, false); db.update(failed); } }
            catch (Exception ignored) { }
        }
    }

    private static void retryExtraction(io.javalin.http.Context ctx, Database db, Path uploads, GeminiExtractor extractor) throws Exception {
        long id = parseId(ctx); if (id < 0) return;
        final Invoice invoice;
        final byte[] bytes;
        synchronized (db) {
            Optional<Invoice> found = db.get(id);
            if (found.isEmpty()) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
            invoice = found.get();
            if ("PROCESSING".equals(invoice.status)) { ctx.status(409).json(Map.of("error", "Invoice extraction is already running.")); return; }
            if (!invoice.extractionFailed) { ctx.status(409).json(Map.of("error", "Only a failed extraction can be retried.")); return; }
            if (!Verifier.present(invoice.storedFileName)) { ctx.status(409).json(Map.of("error", "The original invoice file is unavailable for retry.")); return; }
            Path source = uploads.resolve(Path.of(invoice.storedFileName).getFileName()).normalize();
            if (!source.startsWith(uploads.normalize()) || !Files.isRegularFile(source)) { ctx.status(409).json(Map.of("error", "The original invoice file is unavailable for retry.")); return; }
            bytes = Files.readAllBytes(source);
            invoice.status = "PROCESSING"; invoice.processingStage = "READING_DOCUMENT";
            invoice.extractionMessage = "Retrying extraction from the saved original invoice.";
            invoice.extractionFailed = false; db.update(invoice);
        }
        ctx.status(202).json(invoice);
        Thread worker = new Thread(() -> processUpload(db, id, bytes, invoice.mimeType, extension(invoice.originalFileName), extractor), "invoice-extraction-retry-" + id);
        worker.setDaemon(true); worker.start();
    }

    private static String extension(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        return lower.endsWith(".pdf") ? ".pdf" : lower.endsWith(".png") ? ".png" : ".jpg";
    }

    private static void updateInvoice(io.javalin.http.Context ctx, Database db) throws Exception {
        updateInvoice(ctx, db, Path.of("uploads"));
    }

    private static void updateInvoice(io.javalin.http.Context ctx, Database db, Path uploads) throws Exception {
        long id = parseId(ctx); if (id < 0) return; Optional<Invoice> found = db.get(id);
        if (found.isEmpty()) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
        Invoice previous = found.get();
        if ("PROCESSING".equals(previous.status)) { ctx.status(409).json(Map.of("error", "Invoice is still processing.")); return; }
        Invoice edited = JSON.readValue(ctx.body(), Invoice.class);
        edited.evidence = previous.evidence; // evidence is server-owned; never accept client-submitted proof
        preserveLineItemEvidence(previous, edited);
        copyData(previous, edited); // preserve server-owned identity, upload, and extraction evidence
        if (!sameInvoiceData(previous, edited)) {
            edited.clerkReviewed = false; edited.reviewedAt = null;
            if (edited.extractionFailed) { edited.extractionFailed = false; edited.extractionMessage = "Invoice fields were edited manually. Review the validation results."; }
        }
        boolean duplicate = db.duplicate(edited, id);
        edited.verification = Verifier.verify(edited, duplicate);
        edited.status = edited.extractionFailed ? "EXTRACTION_FAILED" : duplicate ? "DUPLICATE"
                : requiredFieldsPresent(edited) ? Verifier.status(edited.verification) : "EXTRACTION_INCOMPLETE";
        db.update(edited); ctx.json(prepareInvoiceResponse(edited, db, uploads));
    }

    private static void markReviewed(io.javalin.http.Context ctx, Database db) throws Exception {
        long id = parseId(ctx); if (id < 0) return; Optional<Invoice> found = db.get(id);
        if (found.isEmpty()) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
        Invoice invoice = found.get(); if ("PROCESSING".equals(invoice.status)) { ctx.status(409).json(Map.of("error", "Invoice is still processing.")); return; }
        invoice.clerkReviewed = true; invoice.reviewedAt = Instant.now().toString(); db.update(invoice); ctx.json(invoice);
    }

    static void deleteInvoice(io.javalin.http.Context ctx, Database db, Path uploads) throws Exception {
        long id = parseId(ctx); if (id < 0) return; Database.DeleteResult deleted = db.delete(id);
        if (deleted.invoice() == null) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
        if (deleted.processing()) { ctx.status(409).json(Map.of("error", "Invoice is still processing.")); return; }
        boolean fileDeleted = false;
        if (deleted.pdfExclusive() && deleted.invoice().storedFileName != null) fileDeleted = Files.deleteIfExists(uploads.resolve(Path.of(deleted.invoice().storedFileName).getFileName()));
        ctx.json(Map.of("deleted", true, "fileDeleted", fileDeleted, "message", fileDeleted ? "Invoice and its PDF were deleted." : "Invoice deleted; its file is shared or unavailable."));
    }

    static void auditReport(io.javalin.http.Context ctx, Database db) throws Exception {
        auditReport(ctx, db, Path.of("uploads"));
    }

    static void auditReport(io.javalin.http.Context ctx, Database db, Path uploads) throws Exception {
        long id = parseId(ctx); if (id < 0) return; Optional<Invoice> found = db.get(id);
        if (found.isEmpty()) { ctx.status(404).json(Map.of("error", "Invoice not found.")); return; }
        Invoice invoice = prepareInvoiceResponse(found.get(), db, uploads);
        String part = Verifier.present(invoice.invoiceNumber) ? invoice.invoiceNumber : "invoice-" + invoice.id;
        part = part.replaceAll("[^a-zA-Z0-9._-]", "_");
        ctx.contentType("application/pdf"); ctx.header("Content-Disposition", "attachment; filename=\"invoice-audit-" + part + ".pdf\"");
        ctx.result(AuditReportPdf.render(invoice));
    }

    static Invoice prepareInvoiceResponse(Invoice invoice, Database db) throws Exception {
        return prepareInvoiceResponse(invoice, db, Path.of("uploads"));
    }

    static Invoice prepareInvoiceResponse(Invoice invoice, Database db, Path uploads) throws Exception {
        LOG.info("Preparing saved invoice response id={} status={} evidenceRefreshEligible={}", invoice.id, invoice.status,
                !"PROCESSING".equals(invoice.status) && !invoice.extractionFailed && Verifier.present(invoice.storedFileName)
                        && "application/pdf".equalsIgnoreCase(invoice.mimeType));
        boolean evidenceRefreshed = refreshInvoiceEvidenceFromOriginal(invoice, uploads);
        if (evidenceRefreshed && !"PROCESSING".equals(invoice.status) && !invoice.extractionFailed) {
            boolean duplicate = db.duplicate(invoice, invoice.id);
            invoice.verification = Verifier.verify(invoice, duplicate);
            invoice.status = duplicate ? "DUPLICATE" : requiredFieldsPresent(invoice)
                    ? Verifier.status(invoice.verification) : "EXTRACTION_INCOMPLETE";
            db.update(invoice);
            LOG.info("Persisted refreshed invoice evidence id={} invoiceEvidenceCount={} status={}", invoice.id,
                    invoice.evidence == null ? 0 : invoice.evidence.size(), invoice.status);
        }
        if ("EXTRACTION_INCOMPLETE".equals(invoice.status)) {
            invoice.verification = Verifier.verify(invoice, db.duplicate(invoice, invoice.id));
            String recalculatedStatus = requiredFieldsPresent(invoice) ? Verifier.status(invoice.verification) : "EXTRACTION_INCOMPLETE";
            if (!recalculatedStatus.equals(invoice.status)) { invoice.status = recalculatedStatus; db.update(invoice); }
        }
        if (!"PROCESSING".equals(invoice.status) && !"DUPLICATE".equals(invoice.status) && !invoice.extractionFailed && !requiredFieldsPresent(invoice)) {
            boolean hasAnyValues = hasInvoiceValues(invoice);
            String newStatus = hasAnyValues ? "EXTRACTION_INCOMPLETE" : "EXTRACTION_FAILED";
            if (!hasAnyValues) {
                invoice.extractionFailed = true;
                if (!Verifier.present(invoice.extractionMessage)) invoice.extractionMessage = "No invoice fields were extracted. Retry from the saved original or enter them manually.";
            }
            if (!newStatus.equals(invoice.status)) { invoice.status = newStatus; db.update(invoice); }
        }
        if (!"PROCESSING".equals(invoice.status) && invoice.extractionMessage != null && invoice.extractionMessage.startsWith("Preparing the review page")) {
            invoice.extractionMessage = null; db.update(invoice);
        }
        return invoice;
    }

    private static boolean refreshInvoiceEvidenceFromOriginal(Invoice invoice, Path uploads) {
        if ("PROCESSING".equals(invoice.status) || invoice.extractionFailed
                || !Verifier.present(invoice.storedFileName) || !"application/pdf".equalsIgnoreCase(invoice.mimeType)) return false;
        boolean missingInvoiceEvidence = false;
        for (String field : new String[]{"vendorName", "vendorAddress", "vendorGstin", "buyerName", "buyerAddress", "buyerGstin",
                "invoiceNumber", "invoiceDate", "dueDate", "purchaseOrderNumber", "currency", "subtotal", "discount", "discountRate",
                "taxableValue", "taxRate", "cgst", "sgst", "igst", "tax", "shipping", "grandTotal", "paymentDetails"}) {
            String value;
            try { value = (String) Invoice.class.getField(field).get(invoice); }
            catch (ReflectiveOperationException ignored) { continue; }
            if (Verifier.present(value) && !Verifier.evidenceValid(invoice.evidence == null ? null : invoice.evidence.get(field), value)) {
                Invoice.Evidence existing = invoice.evidence == null ? null : invoice.evidence.get(field);
                LOG.info("Saved invoice evidence refresh required id={} field={} reason={}", invoice.id, field,
                        existing == null ? "missing_field_key" : !Verifier.present(existing.sourceText) ? "missing_source_quote"
                                : existing.sourcePage <= 0 ? "invalid_page" : !existing.sourceVerified ? "quote_not_verified" : "evidence_value_mismatch");
                missingInvoiceEvidence = true; break;
            }
        }
        if (!missingInvoiceEvidence) { LOG.info("Saved invoice evidence already valid id={}", invoice.id); return false; }
        try {
            Path uploadRoot = uploads.toAbsolutePath().normalize();
            Path source = uploadRoot.resolve(Path.of(invoice.storedFileName).getFileName()).normalize();
            if (!source.startsWith(uploadRoot) || !Files.isRegularFile(source)) {
                LOG.warn("Saved invoice evidence refresh skipped id={} reason=original_pdf_not_found", invoice.id); return false;
            }
            List<String> pages = readPdfPages(Files.readAllBytes(source));
            LOG.info("Saved invoice evidence refresh reading original id={} pages={} textChars={}", invoice.id, pages.size(),
                    pages.stream().filter(Objects::nonNull).mapToInt(String::length).sum());
            if (pages.stream().allMatch(page -> page == null || page.isBlank())) {
                LOG.warn("Saved invoice evidence refresh skipped id={} reason=pdf_text_layer_empty", invoice.id); return false;
            }
            GeminiExtractor.verifyInvoiceEvidence(invoice, pages);
            return true;
        } catch (IOException | RuntimeException unreadableOriginal) {
            LOG.error("Saved invoice evidence refresh failed id={} error={}", invoice.id, unreadableOriginal.getClass().getSimpleName());
            return false;
        }
    }

    private static boolean requiredFieldsPresent(Invoice invoice) {
        return Verifier.present(invoice.vendorName) && Verifier.present(invoice.invoiceNumber) && Verifier.present(invoice.invoiceDate)
                && Verifier.present(invoice.currency) && Verifier.present(invoice.subtotal)
                && (Verifier.present(invoice.tax) || validTaxComponents(invoice))
                && Verifier.present(invoice.grandTotal);
    }

    private static boolean validTaxComponents(Invoice invoice) {
        boolean cgst = Verifier.present(invoice.cgst), sgst = Verifier.present(invoice.sgst), igst = Verifier.present(invoice.igst);
        if (igst) return !cgst && !sgst && validAmount(invoice.igst);
        return cgst && sgst && validAmount(invoice.cgst) && validAmount(invoice.sgst);
    }

    private static boolean validAmount(String value) {
        if (!Verifier.present(value)) return false;
        try { return new java.math.BigDecimal(value.replace(",", "").replaceAll("(?i)^INR\\s*", "")).signum() >= 0; }
        catch (NumberFormatException error) { return false; }
    }

    private static boolean hasInvoiceValues(Invoice invoice) {
        return Verifier.present(invoice.vendorName) || Verifier.present(invoice.vendorAddress) || Verifier.present(invoice.vendorGstin)
                || Verifier.present(invoice.buyerName) || Verifier.present(invoice.buyerAddress) || Verifier.present(invoice.buyerGstin)
                || Verifier.present(invoice.invoiceNumber) || Verifier.present(invoice.invoiceDate) || Verifier.present(invoice.dueDate)
                || Verifier.present(invoice.purchaseOrderNumber) || Verifier.present(invoice.currency) || Verifier.present(invoice.subtotal)
                || Verifier.present(invoice.discount) || Verifier.present(invoice.taxableValue) || Verifier.present(invoice.cgst)
                || Verifier.present(invoice.sgst) || Verifier.present(invoice.igst) || Verifier.present(invoice.tax)
                || Verifier.present(invoice.shipping) || Verifier.present(invoice.grandTotal) || Verifier.present(invoice.paymentDetails)
                || (invoice.lineItems != null && !invoice.lineItems.isEmpty());
    }

    static void advanceStage(Invoice invoice, String stage, String message, boolean preserveExtractionResult) {
        invoice.processingStage = stage;
        if (!preserveExtractionResult || invoice.extractionMessage == null || invoice.extractionMessage.startsWith("Preparing the review page")) invoice.extractionMessage = message;
    }

    static List<String> readPdfPages(byte[] bytes) throws IOException {
        try (var document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper(); List<String> pages = new ArrayList<>();
            for (int page = 1; page <= document.getNumberOfPages(); page++) { stripper.setStartPage(page); stripper.setEndPage(page); pages.add(stripper.getText(document)); }
            return pages;
        }
    }

    static String processingFailureMessage(Exception error) {
        if (error instanceof org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException) return "The PDF is password-protected. Remove its password and upload it again.";
        if (error instanceof IOException) return "The PDF is corrupted, incomplete, or password-protected and could not be read.";
        return "Invoice processing failed. Review the original document and try again.";
    }

    static boolean isPdfFilename(String filename) {
        if (filename == null || filename.isBlank()) return false;
        String name = Path.of(filename).getFileName().toString();
        int extensionStart = name.lastIndexOf('.');
        return extensionStart > 0 && ".pdf".equals(name.substring(extensionStart).toLowerCase(Locale.ROOT));
    }

    static boolean matchesFileSignature(String ext, byte[] bytes) {
        if (bytes == null) return false;
        return switch (ext.toLowerCase(Locale.ROOT)) {
            case ".pdf" -> new String(bytes, 0, Math.min(bytes.length, 1024), java.nio.charset.StandardCharsets.ISO_8859_1).contains("%PDF-");
            case ".png" -> bytes.length >= 8 && Arrays.equals(Arrays.copyOf(bytes, 8), new byte[]{(byte)137,80,78,71,13,10,26,10});
            case ".jpg", ".jpeg" -> bytes.length >= 3 && (bytes[0]&255)==255 && (bytes[1]&255)==216 && (bytes[2]&255)==255;
            default -> false;
        };
    }

    static boolean mimeMatchesExtension(String mime, String ext) {
        if (mime == null || mime.isBlank() || mime.equalsIgnoreCase("application/octet-stream")) return true;
        return switch (ext.toLowerCase(Locale.ROOT)) { case ".pdf" -> mime.equalsIgnoreCase("application/pdf"); case ".png" -> mime.equalsIgnoreCase("image/png"); case ".jpg", ".jpeg" -> mime.equalsIgnoreCase("image/jpeg"); default -> false; };
    }

    static boolean sameInvoiceData(Invoice a, Invoice b) {
        String[] fields = {"vendorName", "vendorAddress", "vendorGstin", "buyerName", "buyerAddress", "buyerGstin", "invoiceNumber", "invoiceDate", "dueDate", "purchaseOrderNumber", "currency", "subtotal", "discount", "discountRate", "taxableValue", "taxRate", "cgst", "sgst", "igst", "tax", "shipping", "grandTotal", "paymentDetails"};
        for (String field : fields) try { if (!Objects.equals(Invoice.class.getField(field).get(a), Invoice.class.getField(field).get(b))) return false; } catch (ReflectiveOperationException e) { return false; }
        return Objects.equals(JSON.valueToTree(a.lineItems), JSON.valueToTree(b.lineItems));
    }

    static void preserveLineItemEvidence(Invoice previous, Invoice edited) {
        Map<String, Invoice.LineItem> originalById = new HashMap<>();
        if (previous.lineItems != null) {
            for (Invoice.LineItem line : previous.lineItems) {
                if (line != null && Verifier.present(line.id)) originalById.put(line.id, line);
            }
        }
        if (edited.lineItems == null) {
            edited.lineItems = new ArrayList<>();
            return;
        }
        for (Invoice.LineItem line : edited.lineItems) {
            if (line == null) continue;
            Invoice.LineItem original = Verifier.present(line.id) ? originalById.get(line.id) : null;
            line.evidence = original == null || original.evidence == null
                    ? new LinkedHashMap<>() : original.evidence;
        }
    }

    /** Supplements incomplete AI output only with values independently parsed and quoted from the PDF text layer. */
    static void mergeMissingLocalFields(Invoice target, Invoice local) {
        if (target.evidence == null) target.evidence = new LinkedHashMap<>();
        String[] fields = {"vendorName", "vendorAddress", "vendorGstin", "buyerName", "buyerAddress", "buyerGstin",
                "invoiceNumber", "invoiceDate", "dueDate", "purchaseOrderNumber", "currency", "taxRate", "discountRate",
                "subtotal", "discount", "taxableValue", "cgst", "sgst", "igst", "tax", "shipping", "grandTotal", "paymentDetails"};
        for (String field : fields) {
            try {
                java.lang.reflect.Field property = Invoice.class.getField(field);
                String current = (String) property.get(target);
                String fallback = (String) property.get(local);
                Invoice.Evidence fallbackEvidence = local.evidence == null ? null : local.evidence.get(field);
                if (!Verifier.present(current) && Verifier.present(fallback) && fallbackEvidence != null) {
                    property.set(target, fallback);
                    target.evidence.put(field, fallbackEvidence);
                } else if (Verifier.present(current) && current.equals(fallback) && fallbackEvidence != null
                        && !Verifier.evidenceValid(target.evidence.get(field), current)) {
                    target.evidence.put(field, fallbackEvidence);
                }
            } catch (ReflectiveOperationException ignored) { }
        }
        if ((target.lineItems == null || target.lineItems.isEmpty()) && local.lineItems != null && !local.lineItems.isEmpty()) {
            target.lineItems = local.lineItems;
        }
    }

    private static void copyData(Invoice source, Invoice target) {
        target.id=source.id; target.originalFileName=source.originalFileName; target.storedFileName=source.storedFileName; target.mimeType=source.mimeType; target.documentSha256=source.documentSha256; target.createdAt=source.createdAt;
        target.extractionFailed=source.extractionFailed;
        if (target.evidence == null || target.evidence.isEmpty()) target.evidence=source.evidence == null ? new LinkedHashMap<>() : source.evidence;
        target.extractionMessage=source.extractionMessage; target.processingStage=source.processingStage;
        if (target.lineItems == null) target.lineItems = new ArrayList<>();
    }
    private static long parseId(io.javalin.http.Context ctx) {
        try { long id=Long.parseLong(ctx.pathParam("id")); if(id<=0) throw new NumberFormatException(); return id; }
        catch (NumberFormatException error) { ctx.status(400).json(Map.of("error", "Invalid invoice id.")); return -1; }
    }
}
