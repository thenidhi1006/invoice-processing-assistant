# Questions and assumptions

## Questions for the council

- Which currencies and locale conventions should the system support (including date order and decimal separators)?
- What upload size limit, retention period, and document deletion policy apply to real invoices?
- Should clerks be able to edit invoices after submission, and should changes require an audit history?
- What is the council's required duplicate matching policy beyond normalized vendor name and invoice number?
- Is a Gemini hosted service approved for invoice content, or must extraction run in an approved private environment?
- Which identity provider, user roles, and approval workflow should be used for production?
- Which VAT/tax rules and rounding tolerance should apply to local procurement?
- Which fields and evidence checks are mandatory before a clerk may mark a case reviewed, and what external approval process follows?
- Should supported fallback labels and table conventions be defined by council templates, or should the service continue to accept conservative generic patterns?

## MVP assumptions

- Only PDF, PNG, JPG, and JPEG uploads are accepted, with a 15 MB limit.
- The service listens on port 7070 and stores SQLite data in `backend/data/invoices.db` when run from `backend/`.
- Persisted dates are ISO `YYYY-MM-DD`; fallback numeric dates are parsed only when their order is unambiguous. Ambiguous dates remain empty for clerk attention.
- Digital PDF text is extracted with PDFBox. Scanned/image-only PDFs are not OCR'd; the form remains available for manual entry.
- Image invoices use Gemini image understanding. The Gemini key is optional; if absent or the service fails, extraction stays empty and the reason is shown.
- Each Gemini field should include a source quote, 1-based page, and confidence label. PDF quotes are cross-checked against PDFBox page text; image quotes are not OCR-verified and always require clerk confirmation.
- Confidence is a model self-report, not a calibrated probability. Only `high` confidence with a verified PDF text quote is eligible to pass the evidence check.
- PDFBox text coordinates are not captured in this MVP, so the detail panel navigates to the source page and shows the quote without drawing a highlight.
- Vendor plus invoice number are normalized for case and whitespace when detecting possible duplicates.
- Local PDFBox fallback recognizes common invoice labels and table layouts, including labeled/multiline addresses and payment blocks; it does not infer values from arbitrary visual placement. Unrecognized or ambiguous fields remain missing or lower confidence.
- Fallback money parsing supports common currencies and decimal/grouping punctuation, but accounting locale conventions should be confirmed with the council before broad production use.
- Verification status is advisory only. The clerk can mark an invoice reviewed, but this does not approve or pay it.
- This MVP has no authentication, role enforcement, audit trail, or automated document retention/deletion.
