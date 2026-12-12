# Verification log

Run date: 12 December 2026. Commands ran in the existing backend and frontend directories. The five end-to-end invoice PDFs are generated in JUnit temporary storage; no live database, saved PDF, or existing invoice row was modified.

## Upload-to-API invoice runs

`MainApiWorkflowTest.differentInvoiceLayoutsUsePdfBoxFallbackThroughUploadPersistenceAndApiWhenGeminiReturns503` starts the real Javalin routes and a local Gemini-compatible HTTP endpoint. That endpoint returns HTTP 503 for every request. The production retry code makes one initial call plus three retries for each invoice (20 requests across five uploads), then PDFBox fallback parses the uploaded original. The test polls each record, checks calculations/status/evidence, checks persisted API readback, and confirms all five uploaded original PDFs remain in the isolated upload directory.

| Fixture/layout and expected outcome | Actual result | Error / verification |
|---|---|---|
| Meridian Works, EUR, labeled supplier/customer addresses, pipe-delimited line, discount, VAT, shipping and payment block. Expected subtotal 1,000.00; discount 100.00; taxable 900.00; VAT 180.00; total 1,110.00; READY. | PASS. All expected values parsed; Java calculated taxable value 900.00, tax 180.00, and total 1,110.00. | No error. One line item and local source evidence were persisted. API reread reports `PDFBOX_LOCAL_FALLBACK`, verified quote and page. |
| Pacific Data, USD, bill-to labels, wrapped addresses, whitespace-aligned table, unambiguous US numeric dates, IGST and delivery fee. Expected subtotal 1,500.00; discount 50.00; taxable 1,450.00; IGST 261.00; total 1,731.00; READY. | PASS. All expected values parsed and independently validated. | No error. Explicit vendor label is required for high-confidence local identity; an unlabeled masthead is kept at medium confidence and would require review. |
| Harbor Books, GBP, alternate seller/invoice labels, pipe table and sales tax. Expected subtotal 200.00; tax 10.00; total 210.00; READY. | PASS. | No error. Exact line quote, page number, DB persistence and API readback verified. |
| Maple Systems, CAD, “Date of Invoice”, sub-total, discount, HST and wrapped item format. Expected subtotal 500.00; discount 25.00; taxable 475.00; HST 61.75; total 536.75; READY. | PASS. | No error. Java discount, tax-rate and total checks all passed; source evidence returned after persistence. |
| Blue Harbor, EUR, multiline vendor/invoice/subtotal fields, ISO date and text table. Expected subtotal 300.00; tax 24.00; total 324.00; READY. | PASS. | No error. Split label/value extraction retained quotes from the source PDF text; persisted evidence returned by API. |

All five documents exercised actual multipart upload, HTTP 503 retries, PDFBox text extraction, fallback parsing, evidence matching, independent `BigDecimal` checks, duplicate lookup, SQLite insert/update, GET API response and original file retention. The five invoices had distinct document hashes and created five distinct records in the temporary test database. The test reopens each saved PDF and checks that persisted vendor quote text occurs in its extracted source text after whitespace normalization (PDFBox represents line endings as CRLF while the evidence quote stores normalized line breaks); it also checks the cited page exists.

## Other backend coverage

| Check | Actual result | How verified |
|---|---|---|
| Full backend Maven suite | PASS: 75 tests, 0 failures, 0 errors, 2 skipped. | `mvn clean -DforkCount=0 test`; one-process mode was used because the host could not allocate another JVM from its paging file. |
| Skipped sample invoice PDF | 1 skipped. | `SampleInvoicePdfTest` requires ignored local `sample_supplier_invoice.pdf`, unavailable in this workspace. |
| Live Gemini | 1 skipped. | `LiveGeminiWorkflowTest` is opt-in and no live API key/service call was used. Gemini-unavailable behavior was instead exercised with a local 503 server. |
| Retry bounds and permanent errors | PASS. | `GeminiMockIntegrationTest` verifies 503 retry then success, exhaustion after four total attempts, and non-retried permanent HTTP failures. |
| Saved invoice evidence refresh | PASS. | `SavedInvoiceEvidenceRefreshTest` checks revalidation/persistence through saved-invoice API flow; the suite logs refreshed evidence and status. |
| Duplicate upload and existing workflow behavior | PASS. | `MainApiWorkflowTest` verifies exact-byte upload returns the existing database record, does not start another extraction, and preserves original PDF content. |
| Calculations, evidence, and review status | PASS. | `VerifierTest` and parser/API workflow tests check line math, subtotal, discounts, GST/IGST/VAT/HST, totals, missing evidence, duplicates, and review status. |
| Frontend production build | PASS. | `npm run build`: Vite transformed 17 modules and emitted production assets successfully. |

The targeted five-invoice run initially exposed address-label leakage, a payment block that included a following Notes section, and a medium-confidence unlabeled vendor name. The parser was corrected to keep field values separate from source quotes and stop at the next section. The unlabeled masthead remains intentionally review-only; the passing fixture uses an explicit vendor label. These were real review findings, not suppressed test failures.

## Existing data and limitations

The application database and existing uploaded PDFs were not opened for mutation during this verification. The end-to-end suite uses a temporary SQLite database and upload folder. The optional ignored sample PDF and live Gemini request were not available, so this run does not establish a result for a deployed council database or current Google service availability.

The local fallback is conservative, label- and table-pattern based. It cannot reconstruct arbitrary visual column placement or OCR a scan. Unsupported labels, ambiguous dates/currencies, missing text, or uncertain identity evidence remain flagged for review. Real production template coverage, locale conventions, and council-specific tax rules still need representative source invoices and policy confirmation.
