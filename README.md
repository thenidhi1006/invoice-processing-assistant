# Civic Ledger - Invoice Processing Assistant

A municipal invoice intake and review workspace. Gemini proposes invoice data with source evidence; Java checks the financial arithmetic; the clerk decides what to do next. The app does not approve or pay invoices.

## Features

- Upload PDF files up to 15 MB; preserve the original in local storage.
- Use Gemini (`gemini-3.8-flash`) to propose vendor name/GSTIN, invoice number and dates, PO number, line items, currency, tax rate, subtotal, tax, and total. Temporary 408/429/5xx failures receive one initial request and at most three exponential-backoff retries; permanent API errors are returned without repeated retry.
- When Gemini fails and a PDF has searchable text, use the conservative PDFBox local parser for recognized labels, wrapped address/payment blocks, common delimited/whitespace line tables, and supported tax labels (GST components, IGST, VAT, HST, and sales tax). Every local value carries a source quote and page. Unrecognized or ambiguous fields remain missing or require review; a scanned PDF needs Gemini/OCR.
- Store page number, source quote, model confidence label, verification method, and optional coordinates for each extracted field and line item.
- Validate PDF quotes against PDFBox-extracted page text. Display image quotes as AI-provided and unverified until a clerk checks the image.
- Click evidence beside a field to navigate the original PDF to its page and inspect the source quote. Images display alongside their quote.
- Edit invoice fields and line items, then save and rerun Java validation.
- Independently calculate quantity times unit price, line totals, subtotal, tax, and grand total with `BigDecimal`, two-decimal rounding, and a 0.02 tolerance. Line checks report extracted amounts, calculated amounts, and discrepancies.
- Distinguish processing, extraction failure, incomplete extraction, clerk review, ready-for-review, and possible invoice duplicates. Failed extraction can be retried against the saved original without creating another invoice row.
- Detect byte-identical documents with SHA-256 before Gemini processing. Exact-document duplicates are returned separately from possible vendor/invoice-number duplicates.
- Generate a separate audit-report PDF from saved invoice, evidence, calculation, validation, warning, and review data. The original invoice remains available through separate open and download actions.
- Detect normalized duplicate vendor/invoice-number combinations and display passed/failed verification checks.
- Mark the invoice as reviewed by a clerk. This action does not approve it or authorize payment.
- SQLite invoice history, dashboard counts, search, and status filters.

## Architecture

- `frontend/`: React, Vite, JavaScript, and CSS. Vite proxies `/api` and `/uploads` to `http://localhost:7070`.
- `backend/`: Java 25, Maven, Javalin, SQLite JDBC, Jackson, PDFBox, and Java `HttpClient` for Gemini REST requests.
- Invoice values, evidence, verification, and review timestamp are saved in SQLite. Original documents are stored in `backend/uploads/`.

Gemini output is candidate extraction only. The backend checks PDF quote provenance and recalculates validation after edits. Only high-confidence evidence that matches extracted PDF text can pass the evidence check. A passing status means only "Ready for review" by a clerk.

## Requirements

- Java 25 and Maven 3.9+
- Node.js 20.19+ (or 22.12+) and npm
- Optional Gemini API key for extraction

## Setup and run (Windows PowerShell)

Open two terminals at the repository root. To configure Gemini, copy `.env.example` to `.env` at the repository root and replace the placeholder with a newly generated Google AI Studio API key. Keep `.env` private; it is ignored by Git. The backend loads root `.env` and `backend/.env`; process environment variables take precedence. Restart the backend after changing configuration.

Backend terminal:

```powershell
cd backend
mvn test
mvn exec:java
```

Frontend terminal:

```powershell
cd frontend
npm install
npm run dev
```

Open `http://localhost:5173`. The backend health route is `http://localhost:7070/api/health`.

The backend uses the `gemini-3.8-flash` model at Google's `v1beta/models/{model}:generateContent` endpoint. It sends the original PDF bytes as `application/pdf` inline data alongside PDFBox page text, requests JSON constrained by a response schema, and validates quotes against the original PDF text layer. It uses bounded timeouts and up to three exponential-backoff retries for temporary failures. Scanned PDFs are also sent as PDF bytes; because they have no searchable text layer, their quotes require visual review. The API key is sent only in the `x-goog-api-key` request header and is never logged or persisted. When enabled, invoice content is sent to Google's Gemini API; confirm the council's data policy before sending real documents.

Backend environment variables: `GEMINI_API_KEY`, `PORT` (default `7070`), `DB_PATH` (default `data/invoices.db`, relative to `backend/`), and `UPLOAD_DIR` (default `uploads`, relative to `backend/`). Set `VITE_BACKEND_URL` when the backend uses a non-default port; the Vite proxy defaults to `http://localhost:7070`. `.env.example` contains placeholders only; Java reads OS environment variables and local `.env` files.

Vite listens on the local network. Current development URL for this machine: `http://192.168.0.138:5173`. Use the machine's current LAN IPv4 address if it changes.

## Tests

```powershell
cd backend
mvn test
```

```powershell
cd frontend
npm run lint
npm run build
```

The backend suite includes deterministic math/evidence cases, duplicate detection, upload/retry/edit/delete/report API workflows, and a five-format upload/API test with a local Gemini endpoint returning HTTP 503. `SampleInvoicePdfTest` reads the local ignored `sample_supplier_invoice.pdf` when present and skips in a clean checkout without that PDF. `LiveGeminiWorkflowTest` is opt-in and sends only generated synthetic invoices to Gemini: run `mvn "-Dgemini.live.test=true" "-Dtest=LiveGeminiWorkflowTest" test`. The five files in `test-invoices/` are descriptive text cases, not uploadable PDFs; the new end-to-end PDFs are generated in a test temp directory and do not touch saved application data.

## Verification run and sample invoice

The local sample PDF was read with PDFBox. It contains vendor NORTHSTAR OFFICE SUPPLIES, GSTIN `29AABCN1234F1Z5`, invoice `NS-2026-1048`, PO `PO-CC-7781`, three line items, subtotal INR 22,000.00, GST INR 3,960.00, and grand total INR 25,960.00. The sample test matched source text and Java independently validated the calculations.

Live Gemini was not contacted for the five-format fallback test. It exercised the actual configured extraction client against a local HTTP endpoint that returned 503 on all four allowed attempts, then exercised upload, PDFBox extraction, evidence verification, Java validation, SQLite persistence, and API readback. See [VERIFICATION_LOG.md](VERIFICATION_LOG.md) for exact outcomes and skipped tests.

## Limitations

- Gemini can read scanned PDFs, but evidence cannot be checked against a text layer and must be visually reviewed.
- Gemini confidence is a model self-report, not a calibrated probability. Low, medium, or uncertain confidence requires human review.
- PDFBox text positions are not currently captured. The viewer navigates to the cited page and shows matching text; it does not draw a coordinate highlight.
- Image quotes are not independently checked by OCR and always require clerk confirmation.
- No authentication, access roles, audit history, document deletion/retention controls, or production deployment hardening.
- Local fallback parsing is rule based and intentionally supports recognizable labels and table patterns rather than arbitrary page geometry; unknown layouts can leave fields missing or require review. Gemini remains a separate extraction dependency.
- Numeric dates are accepted by the fallback only where day/month ordering is unambiguous. Other numeric date orders remain missing for review. Arithmetic tolerance is fixed at 0.02.

## AI tools used

OpenAI Codex was used to inspect and modify the existing application, implement evidence-aware extraction/verification, and update documentation. Gemini is a runtime integration; live Gemini responses were not used to manufacture test results.

See [AI_TOOLS_DISCLOSURE.md](AI_TOOLS_DISCLOSURE.md) for the challenge disclosure.
