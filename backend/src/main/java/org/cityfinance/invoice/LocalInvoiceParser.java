package org.cityfinance.invoice;

import java.text.Normalizer;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Conservative PDFBox text parser. Every populated value is tied to actual page text. */
final class LocalInvoiceParser {
    private static final Pattern AMOUNT = Pattern.compile("(?<![\\p{L}\\d])(?:\\p{Sc}\\s*)?(?:(?:INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)\\s*)?\\(?[-+]?\\d[\\d,]*(?:\\.\\d{1,4})?%?\\)?", Pattern.CASE_INSENSITIVE);
    private static final Pattern DATE = Pattern.compile("(?i)\\b(?:\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}|\\d{1,2}[- /][A-Za-z]{3,9}[- /]\\d{4}|[A-Za-z]{3,9}\\s+\\d{1,2},?\\s+\\d{4}|\\d{1,2}[/-]\\d{1,2}[/-]\\d{4})\\b");
    private static final Pattern MONEY_ONLY = Pattern.compile("^(?:[\\p{Sc}]\\s*)?(?:(?:INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)\\s*)?[-+]?\\d[\\d,]*(?:\\.\\d{1,4})?%?$", Pattern.CASE_INSENSITIVE);
    private static final String[] TAX_COMPONENTS = {"cgst", "sgst", "igst"};
    private LocalInvoiceParser() {}

    private record SourceLine(String text, int page) {}
    private record LabeledValue(String value, String quote, int page, int lineIndex, int lastIndex) {}
    private record AmountToken(String raw, int start, int end) {}

    static Invoice parse(List<String> pages) {
        Invoice invoice = new Invoice();
        invoice.evidence = new LinkedHashMap<>();
        invoice.lineItems = new ArrayList<>();
        if (pages == null || pages.isEmpty()) return invoice;
        List<SourceLine> lines = flatten(pages);
        parseScalarFields(invoice, lines);
        parseIdentityAndAddressBlocks(invoice, lines);
        parsePaymentDetails(invoice, lines);
        parseLineItems(invoice, lines);
        return invoice;
    }

    private static List<SourceLine> flatten(List<String> pages) {
        List<SourceLine> result = new ArrayList<>();
        for (int page = 0; page < pages.size(); page++) {
            String content = pages.get(page) == null ? "" : pages.get(page);
            for (String line : content.split("\\R", -1)) result.add(new SourceLine(line.strip(), page + 1));
        }
        return result;
    }

    private static void parseScalarFields(Invoice invoice, List<SourceLine> lines) {
        for (int n = 0; n < lines.size(); n++) {
            SourceLine line = lines.get(n);
            String text = line.text();
            if (text.isBlank()) continue;
            if (invoice.invoiceNumber == null) setFromLabel(invoice, "invoiceNumber", lines, n, "invoice\\s*(?:number|no\\.?|#|id)");
            if (invoice.invoiceDate == null) setDateFromLabel(invoice, lines, n, "invoice\\s*date|date\\s+of\\s+invoice");
            if (invoice.dueDate == null) setDateFromLabel(invoice, lines, n, "(?:due|payment\\s+due)\\s*date");
            if (invoice.purchaseOrderNumber == null) setFromLabel(invoice, "purchaseOrderNumber", lines, n, "(?:purchase\\s*order|po)\\s*(?:number|no\\.?|#|ref(?:erence)?)?");
            setAmountFromLabel(invoice, "subtotal", lines, n, "sub[ -]*total|net\\s+amount|net\\s+subtotal|amount\\s+before\\s+tax");
            setAmountFromLabel(invoice, "discount", lines, n, "discount(?:\\s+amount)?");
            setRateFromLabel(invoice, "discountRate", lines, n, "discount(?:\\s+rate)?");
            setAmountFromLabel(invoice, "taxableValue", lines, n, "taxable\\s*(?:value|amount|base)");
            setAmountFromLabel(invoice, "cgst", lines, n, "central\\s+gst|cgst");
            setAmountFromLabel(invoice, "sgst", lines, n, "state\\s+gst|sgst");
            setAmountFromLabel(invoice, "igst", lines, n, "integrated\\s+gst|igst");
            setAmountFromLabel(invoice, "shipping", lines, n, "shipping(?:\\s+fee)?|freight(?:\\s+charge)?|delivery(?:\\s+(?:charge|fee))?");
            setAmountFromLabel(invoice, "grandTotal", lines, n, "grand\\s+total|amount\\s+due|total\\s+payable|invoice\\s+total|balance\\s+due|total\\s+due|amount\\s+payable");
            setAmountFromLabel(invoice, "tax", lines, n, "total\\s+(?:gst|tax|vat|hst)|(?:gst|tax|vat|hst)\\s+(?:amount|total)|total\\s+tax\\s+amount");

            // Only an explicitly aggregate rate belongs in taxRate. CGST @ 9% and
            // SGST @ 9% are components, not an aggregate 9% tax rate.
            if (invoice.taxRate == null && !hasTaxComponentLabel(text)) {
                setRateFromLabel(invoice, "taxRate", lines, n, "(?:gst|vat|hst|sales\\s+tax|tax)\\s*(?:rate|@)");
            }
            if (invoice.taxRate == null && startsWithLabel(text, "integrated\\s+gst|igst")) {
                setRateFromLabel(invoice, "taxRate", lines, n, "(?:integrated\\s+gst|igst)\\s*(?:@|rate)?");
            }
            if (invoice.currency == null) setCurrency(invoice, line);
        }
    }

    private static void parseIdentityAndAddressBlocks(Invoice invoice, List<SourceLine> lines) {
        for (int n = 0; n < lines.size(); n++) {
            if (invoice.vendorName == null) {
                LabeledValue vendor = labeledValue(lines, n, "(?:vendor|seller|supplier|merchant|from)");
                if (vendor != null && plausibleName(vendor.value())) set(invoice, "vendorName", vendor);
            }
            if (invoice.buyerName == null) {
                LabeledValue buyer = labeledValue(lines, n, "(?:bill\\s*to|billed\\s*to|buyer|customer|client|invoice\\s*to|sold\\s*to)");
                if (buyer != null && plausibleName(buyer.value())) set(invoice, "buyerName", buyer);
            }
            if (invoice.vendorGstin == null) setFromLabel(invoice, "vendorGstin", lines, n, "(?:vendor\\s+)?gstin|vat\\s*(?:id|number)|tax\\s*(?:id|registration(?:\\s+number)?)");
            if (invoice.buyerGstin == null) setFromLabel(invoice, "buyerGstin", lines, n, "(?:buyer|customer)\\s+gstin");
            if (invoice.vendorAddress == null) {
                LabeledValue address = labeledValue(lines, n, "(?:vendor|seller|supplier|merchant)\\s+address");
                if (address != null) set(invoice, "vendorAddress", withAddressContinuation(lines, address, n));
            }
            if (invoice.buyerAddress == null) {
                LabeledValue address = labeledValue(lines, n, "(?:buyer|customer|billing|bill\\s*to)\\s+address");
                if (address != null) set(invoice, "buyerAddress", withAddressContinuation(lines, address, n));
            }
        }
        if (invoice.vendorName == null) inferMastheadVendor(invoice, lines);
        if (invoice.vendorAddress == null && invoice.vendorName != null) {
            LabeledValue block = addressAfterName(invoice.vendorName, invoice.evidence.get("vendorName"), lines, true);
            if (block != null) set(invoice, "vendorAddress", block);
        }
        if (invoice.buyerAddress == null && invoice.buyerName != null) {
            LabeledValue block = addressAfterName(invoice.buyerName, invoice.evidence.get("buyerName"), lines, false);
            if (block != null) set(invoice, "buyerAddress", block);
        }
    }

    private static LabeledValue withAddressContinuation(List<SourceLine> lines, LabeledValue first, int labelLine) {
        int start = first.lastIndex() + 1;
        List<Integer> quoteIndices = new ArrayList<>(range(first.lineIndex(), first.lastIndex()));
        List<String> valueLines = new ArrayList<>();
        if (!first.value().isBlank()) valueLines.add(first.value());
        for (int n = start; n < lines.size() && valueLines.size() < 5; n++) {
            SourceLine line = lines.get(n);
            if (line.page() != first.page() || line.text().isBlank() || isSectionOrFieldLabel(line.text())) break;
            if (isLikelyIdentityNoise(line.text())) break;
            quoteIndices.add(n);
            valueLines.add(line.text());
        }
        LabeledValue quote = blockValue(lines, quoteIndices, first.page(), first.lineIndex(), quoteIndices.getLast());
        return new LabeledValue(String.join("\n", valueLines), quote.quote(), first.page(), first.lineIndex(), quoteIndices.getLast());
    }

    private static LabeledValue addressAfterName(String name, Invoice.Evidence nameEvidence, List<SourceLine> lines, boolean vendor) {
        if (nameEvidence == null || !Verifier.present(nameEvidence.sourceText)) return null;
        int nameLine = -1;
        for (int n = 0; n < lines.size(); n++) {
            if (lines.get(n).page() == nameEvidence.sourcePage && fold(lines.get(n).text()).contains(fold(name))) { nameLine = n; break; }
        }
        if (nameLine < 0) return null;
        List<Integer> indices = new ArrayList<>();
        int page = lines.get(nameLine).page();
        for (int n = nameLine + 1; n < lines.size() && indices.size() < 4; n++) {
            SourceLine line = lines.get(n);
            if (line.page() != page || line.text().isBlank() || isSectionOrFieldLabel(line.text()) || isLikelyIdentityNoise(line.text())) break;
            if (!looksLikeAddress(line.text())) break;
            indices.add(n);
        }
        if (indices.isEmpty()) return null;
        return blockValue(lines, indices, page, indices.getFirst(), indices.getLast());
    }

    private static void inferMastheadVendor(Invoice invoice, List<SourceLine> lines) {
        int first = -1;
        for (int n = 0; n < lines.size(); n++) if (!lines.get(n).text().isBlank()) { first = n; break; }
        if (first < 0) return;
        SourceLine candidate = lines.get(first);
        String text = candidate.text();
        if (text.length() > 100 || isSectionOrFieldLabel(text) || text.matches("(?i).*(invoice|receipt|statement|tax|gst|bill\\s+to).*")) return;
        // A company-name masthead immediately followed by invoice-identifying
        // content is strong document context, even when the PDF omits "Vendor:".
        // Unanchored first-line guesses remain medium confidence for clerk review.
        String following = lines.subList(first + 1, Math.min(lines.size(), first + 9)).stream()
                .filter(line -> line.page() == candidate.page())
                .map(SourceLine::text).collect(java.util.stream.Collectors.joining(" "));
        boolean invoiceMasthead = text.equals(text.toUpperCase(Locale.ROOT))
                && following.matches("(?is).*(?:tax\\s+invoice|invoice\\s*(?:number|no\\.?|#|id)).*");
        set(invoice, "vendorName", new LabeledValue(text, text, candidate.page(), first, first),
                invoiceMasthead ? "high" : "medium");
    }

    private static void parsePaymentDetails(Invoice invoice, List<SourceLine> lines) {
        if (invoice.paymentDetails != null) return;
        for (int n = 0; n < lines.size(); n++) {
            SourceLine line = lines.get(n);
            String labels = "(?:bank\\s*/\\s*payment\\s+details|payment\\s+details|payment\\s+information|bank\\s+details|remittance\\s+details|bank\\s+account\\s+details|payment\\s+terms|payment\\s+method|remit\\s+to)";
            Matcher heading = Pattern.compile("(?i)^\\s*" + labels + "\\s*(?:[:#]|\\s+-\\s*)?\\s*(.*?)\\s*$").matcher(line.text());
            if (!heading.matches()) continue;
            String inline = stripSeparators(heading.group(1));
            List<Integer> indices = new ArrayList<>();
            if (!inline.isBlank()) indices.add(n);
            for (int j = n + 1; j < lines.size() && indices.size() < 8; j++) {
                SourceLine next = lines.get(j);
                if (next.page() != line.page() || next.text().isBlank() || isPaymentBlockEnd(next.text())) break;
                indices.add(j);
            }
            if (!indices.isEmpty()) {
                List<String> valueLines = new ArrayList<>();
                if (!inline.isBlank()) valueLines.add(inline);
                for (int index : indices) if (index != n) valueLines.add(lines.get(index).text());
                LabeledValue block = blockValue(lines, indices, line.page(), n, indices.getLast());
                LabeledValue value = new LabeledValue(String.join("\n", valueLines), block.quote(), line.page(), n, indices.getLast());
                set(invoice, "paymentDetails", value);
                return;
            }
        }
    }

    private static boolean isPaymentBlockEnd(String text) {
        return Pattern.compile("(?i)^\\s*(?:notes?\\b|terms\\b|sub\\s*total\\b|discount\\b|taxable\\b|cgst\\b|sgst\\b|igst\\b|grand\\s+total\\b|amount\\s+due\\b|for\\s+[A-Z].*)").matcher(text).find();
    }

    private static void parseLineItems(Invoice invoice, List<SourceLine> lines) {
        boolean inTable = false, hasHsnColumn = false;
        for (SourceLine source : lines) {
            String text = source.text();
            String normalized = fold(text);
            if ((normalized.contains("description") || normalized.contains("item"))
                    && (normalized.contains("qty") || normalized.contains("quantity"))
                    && (normalized.contains("amount") || normalized.contains("total"))) {
                inTable = true;
                hasHsnColumn = normalized.contains("hsn") || normalized.contains("sac") || normalized.contains("product code");
                continue;
            }
            if (text.isBlank()) continue;
            if (isSectionOrFieldLabel(text) && !looksLikeItemRow(text)) {
                if (isInvoiceSummaryLabel(text)) inTable = false;
                continue;
            }
            // PDFBox sometimes omits or separates table headers. Only accept a complete
            // description + quantity + unit-price + amount row in that case.
            Invoice.LineItem item = parseDelimitedItem(text, source.page(), hasHsnColumn);
            if (item == null) item = parseSpacedItem(text, source.page(), hasHsnColumn);
            if (item != null && (inTable || looksLikeItemRow(text) || hasThreeTrailingNumericCells(text))) {
                invoice.lineItems.add(item);
            }
        }
    }

    private static boolean hasThreeTrailingNumericCells(String text) {
        return Pattern.compile(".*\\s+[0-9][0-9,]*(?:\\.[0-9]{1,4})?\\s+[0-9][0-9,]*(?:\\.[0-9]{1,4})?\\s+[0-9][0-9,]*(?:\\.[0-9]{1,4})?\\s*$").matcher(text).matches();
    }

    private static Invoice.LineItem parseDelimitedItem(String text, int page, boolean hasHsnColumn) {
        String[] columns = text.split("\\s*\\|\\s*", -1);
        if (columns.length < 4) columns = text.split("\\t+", -1);
        if (columns.length < 4) return null;
        List<String> values = new ArrayList<>();
        for (String column : columns) if (!column.isBlank()) values.add(column.strip());
        if (values.size() < 4 || !MONEY_ONLY.matcher(cleanNumericCell(values.get(values.size() - 1))).matches()) return null;
        if (!MONEY_ONLY.matcher(cleanNumericCell(values.get(values.size() - 2))).matches()) return null;
        int start = isInteger(values.getFirst()) ? 1 : 0;
        if (values.size() - start < 4) return null;
        String description = values.get(start++);
        String hsn = null;
        if (hasHsnColumn && values.size() - start >= 4 && looksLikeHsn(values.get(start))) hsn = values.get(start++);
        String quantity = cleanNumericCell(values.get(start++));
        String price = cleanNumericCell(values.get(start++));
        String amount = cleanNumericCell(values.get(start));
        return makeLine(description, hsn, quantity, price, amount, text, page);
    }

    private static Invoice.LineItem parseSpacedItem(String text, int page, boolean hasHsnColumn) {
        Matcher row = Pattern.compile("^(?:\\s*\\d{1,3}[.)]?\\s+)?(.+?)\\s+([0-9]+(?:\\.[0-9]+)?)(?:\\s*(?:pcs?|pieces?|units?|ea|hours?|hrs?|kg|kgs?|boxes?|sets?))?\\s+(?:[\\p{Sc}]\\s*)?(?:INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,4})?)\\s+(?:[\\p{Sc}]\\s*)?(?:INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)?\\s*([0-9][0-9,]*(?:\\.[0-9]{1,4})?)$", Pattern.CASE_INSENSITIVE).matcher(text);
        if (!row.matches() || isInvoiceSummaryLabel(text)) return null;
        String description = row.group(1).strip();
        String hsn = null;
        Matcher code = Pattern.compile("^(.*?)(?:\\s+)([A-Z0-9][A-Z0-9./-]{3,15})$", Pattern.CASE_INSENSITIVE).matcher(description);
        if (code.matches() && hasHsnColumn) {
            hsn = code.group(2); description = code.group(1).strip();
        }
        return makeLine(description, hsn, row.group(2), row.group(3), row.group(4), text, page);
    }

    private static Invoice.LineItem makeLine(String description, String hsn, String quantity, String price, String amount, String quote, int page) {
        if (!Verifier.present(description) || !isNumeric(quantity) || !isNumeric(price) || !isNumeric(amount)) return null;
        Invoice.LineItem item = new Invoice.LineItem();
        item.id = UUID.randomUUID().toString(); item.description = description;
        item.hsnSac = Verifier.present(hsn) ? hsn : null;
        item.quantity = cleanNumericCell(quantity); item.unitPrice = cleanNumericCell(price); item.amount = cleanNumericCell(amount);
        item.evidence = new LinkedHashMap<>();
        evidence(item.evidence, "description", item.description, quote, page);
        if (item.hsnSac != null) evidence(item.evidence, "hsnSac", item.hsnSac, quote, page);
        evidence(item.evidence, "quantity", item.quantity, quote, page);
        evidence(item.evidence, "unitPrice", item.unitPrice, quote, page);
        evidence(item.evidence, "amount", item.amount, quote, page);
        return item;
    }

    private static void setFromLabel(Invoice invoice, String field, List<SourceLine> lines, int n, String label) {
        if (fieldValue(invoice, field) != null) return;
        LabeledValue value = labeledValue(lines, n, label);
        if (value != null) set(invoice, field, value);
    }

    private static void setDateFromLabel(Invoice invoice, List<SourceLine> lines, int n, String label) {
        String field = label.contains("invoice") ? "invoiceDate" : "dueDate";
        if (fieldValue(invoice, field) != null) return;
        LabeledValue raw = labeledValue(lines, n, label);
        if (raw == null) {
            // Same-line date formats without an explicit colon are common.
            Matcher match = Pattern.compile("(?i)^\\s*(?:" + label + ")\\s*[:#-]?\\s*(.+)$").matcher(lines.get(n).text());
            if (!match.matches()) return;
            raw = new LabeledValue(match.group(1).strip(), lines.get(n).text(), lines.get(n).page(), n, n);
        }
        Matcher date = DATE.matcher(raw.value());
        if (!date.find()) {
            for (int j = raw.lastIndex() + 1; j < Math.min(lines.size(), raw.lastIndex() + 3); j++) {
                if (lines.get(j).page() != raw.page()) break;
                date = DATE.matcher(lines.get(j).text());
                if (date.find()) {
                    raw = new LabeledValue(raw.value() + "\n" + lines.get(j).text(), join(lines, raw.lineIndex(), j), raw.page(), raw.lineIndex(), j);
                    break;
                }
            }
        }
        if (!date.find(0)) return;
        LocalDate parsed = parseDate(date.group());
        if (parsed == null) return;
        set(invoice, field, new LabeledValue(parsed.toString(), raw.quote(), raw.page(), raw.lineIndex(), raw.lastIndex()));
    }

    private static void setAmountFromLabel(Invoice invoice, String field, List<SourceLine> lines, int n, String label) {
        if (fieldValue(invoice, field) != null) return;
        LabeledValue raw = labeledValue(lines, n, label);
        if (raw == null) return;
        AmountToken token = lastAmount(raw.value(), true);
        if (token == null) {
            for (int j = raw.lastIndex() + 1; j < Math.min(lines.size(), raw.lastIndex() + 3); j++) {
                if (lines.get(j).page() != raw.page() || isSectionOrFieldLabel(lines.get(j).text())) break;
                AmountToken next = lastAmount(lines.get(j).text(), true);
                if (next != null) {
                    token = next;
                    raw = new LabeledValue(raw.value() + "\n" + lines.get(j).text(), join(lines, raw.lineIndex(), j), raw.page(), raw.lineIndex(), j);
                    break;
                }
            }
        }
        if (token != null) set(invoice, field, new LabeledValue(number(token.raw()), raw.quote(), raw.page(), raw.lineIndex(), raw.lastIndex()));
    }

    private static void setRateFromLabel(Invoice invoice, String field, List<SourceLine> lines, int n, String label) {
        if (fieldValue(invoice, field) != null) return;
        LabeledValue raw = labeledValue(lines, n, label);
        if (raw == null) return;
        Matcher rate = Pattern.compile("(?<![\\d.])([0-9]+(?:\\.[0-9]+)?)\\s*%").matcher(raw.value());
        if (!rate.find()) return;
        set(invoice, field, new LabeledValue(rate.group(1), raw.quote(), raw.page(), raw.lineIndex(), raw.lastIndex()));
    }

    private static LabeledValue labeledValue(List<SourceLine> lines, int n, String labelAlternation) {
        if (n < 0 || n >= lines.size()) return null;
        SourceLine source = lines.get(n);
        String text = source.text();
        Pattern label = Pattern.compile("(?i)^\\s*(?:" + labelAlternation + ")\\s*(?:[:#]|\\s+-\\s*)?\\s*(.*?)\\s*$");
        Matcher match = label.matcher(text);
        if (!match.matches()) return null;
        String value = stripSeparators(match.group(1));
        if (value.isBlank() && n + 1 < lines.size() && lines.get(n + 1).page() == source.page()
                && !lines.get(n + 1).text().isBlank() && !isSectionOrFieldLabel(lines.get(n + 1).text())) {
            return new LabeledValue(lines.get(n + 1).text(), join(lines, n, n + 1), source.page(), n, n + 1);
        }
        return new LabeledValue(value, text, source.page(), n, n);
    }

    private static void setCurrency(Invoice invoice, SourceLine source) {
        String text = source.text();
        Matcher code = Pattern.compile("(?i)\\b(INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)\\b").matcher(text);
        if (code.find()) { set(invoice, "currency", new LabeledValue(code.group(1).toUpperCase(Locale.ROOT), text, source.page(), -1, -1)); return; }
        String folded = Normalizer.normalize(text, Normalizer.Form.NFKC);
        if (folded.indexOf('\u20b9') >= 0) set(invoice, "currency", new LabeledValue("INR", text, source.page(), -1, -1));
        else if (folded.indexOf('\u20ac') >= 0) set(invoice, "currency", new LabeledValue("EUR", text, source.page(), -1, -1));
        else if (folded.indexOf('\u00a3') >= 0) set(invoice, "currency", new LabeledValue("GBP", text, source.page(), -1, -1));
        else if (folded.toLowerCase(Locale.ROOT).contains("yen")) set(invoice, "currency", new LabeledValue("JPY", text, source.page(), -1, -1));
    }

    private static LabeledValue blockValue(List<SourceLine> lines, List<Integer> indices, int page, int first, int last) {
        List<String> parts = new ArrayList<>();
        for (int index : indices) if (index >= 0 && index < lines.size() && lines.get(index).page() == page && !lines.get(index).text().isBlank()) parts.add(lines.get(index).text());
        String text = String.join("\n", parts);
        return new LabeledValue(text, text, page, first, last);
    }

    private static String join(List<SourceLine> lines, int first, int last) {
        List<String> text = new ArrayList<>();
        for (int i = first; i <= last && i < lines.size(); i++) text.add(lines.get(i).text());
        return String.join("\n", text);
    }

    private static List<Integer> range(int first, int last) {
        List<Integer> result = new ArrayList<>();
        for (int i = first; i <= last; i++) result.add(i);
        return result;
    }

    private static void set(Invoice invoice, String field, LabeledValue value) { set(invoice, field, value, "high"); }
    private static void set(Invoice invoice, String field, LabeledValue value, String confidence) {
        if (value == null || !Verifier.present(value.value())) return;
        try {
            Invoice.class.getField(field).set(invoice, value.value().strip());
            evidence(invoice.evidence, field, value.value().strip(), value.quote(), value.page(), confidence);
        } catch (ReflectiveOperationException ignored) { }
    }

    private static void evidence(Map<String, Invoice.Evidence> map, String field, String value, String quote, int page) { evidence(map, field, value, quote, page, "high"); }
    private static void evidence(Map<String, Invoice.Evidence> map, String field, String value, String quote, int page, String confidence) {
        Invoice.Evidence e = new Invoice.Evidence(); e.sourcePage = page; e.sourceText = quote;
        e.confidence = confidence; e.method = "PDFBOX_LOCAL_FALLBACK"; e.verifiedValue = value; e.sourceVerified = true;
        map.put(field, e);
    }

    private static AmountToken lastAmount(String text, boolean excludePercent) {
        Matcher matcher = AMOUNT.matcher(text);
        AmountToken last = null;
        while (matcher.find()) {
            String raw = matcher.group().strip();
            if (excludePercent && raw.endsWith("%")) continue;
            if (number(raw) != null) last = new AmountToken(raw, matcher.start(), matcher.end());
        }
        return last;
    }

    private static String number(String raw) {
        if (raw == null) return null;
        String value = raw.replaceAll("[\\p{Sc},\\s]", "")
                .replaceAll("(?i)(INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF|NZD)", "");
        boolean negative = value.startsWith("(") && value.endsWith(")") || value.startsWith("-");
        value = value.replace("(", "").replace(")", "").replace("+", "").replace("-", "").replace("%", "");
        if (!value.matches("\\d+(?:\\.\\d{1,4})?")) return null;
        return negative ? "-" + value : value;
    }

    private static String cleanNumericCell(String value) { String number = number(value); return number == null ? value.strip() : number; }
    private static boolean numericCell(String value) { return number(value) != null; }
    private static boolean isNumeric(String value) { return number(value) != null; }
    private static boolean isInteger(String value) { return value != null && value.strip().matches("\\d{1,3}"); }
    private static boolean looksLikeHsn(String value) { return value != null && value.strip().matches("(?i)[A-Z0-9][A-Z0-9./-]{3,15}") && value.matches(".*\\d.*"); }
    private static String stripRowNumber(String value) { return value.replaceFirst("^\\s*\\d{1,3}[.)]?\\s+", "").strip(); }
    private static String stripSeparators(String value) { return value == null ? "" : value.replaceFirst("^[\\s:#=–—-]+", "").strip(); }

    private static LocalDate parseDate(String raw) {
        String value = raw.strip().replaceAll("[, ]+", " ");
        for (DateTimeFormatter formatter : List.of(
                DateTimeFormatter.ISO_LOCAL_DATE,
                DateTimeFormatter.ofPattern("d-MMM-uuuu", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("d-MMMM-uuuu", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("d MMM uuuu", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("MMMM d uuuu", Locale.ENGLISH),
                DateTimeFormatter.ofPattern("MMM d uuuu", Locale.ENGLISH))) {
            try { return LocalDate.parse(value.replace(',', ' ').replaceAll("\\s+", " ").strip(), formatter); }
            catch (DateTimeParseException ignored) { }
        }
        Matcher numeric = Pattern.compile("^(\\d{1,2})[/-](\\d{1,2})[/-](\\d{4})$").matcher(value);
        if (numeric.matches()) {
            int first = Integer.parseInt(numeric.group(1)), second = Integer.parseInt(numeric.group(2)), year = Integer.parseInt(numeric.group(3));
            // Only resolve a numeric date if its ordering is unambiguous.
            if (first > 12 && second <= 12) return LocalDate.of(year, second, first);
            if (second > 12 && first <= 12) return LocalDate.of(year, first, second);
        }
        return null;
    }

    private static boolean hasTaxComponentLabel(String text) { return startsWithLabel(text, "central\\s+gst|cgst|state\\s+gst|sgst|integrated\\s+gst|igst"); }
    private static boolean startsWithLabel(String text, String label) { return Pattern.compile("(?i)^\\s*(?:" + label + ")\\b").matcher(text).find(); }
    private static boolean matchesLabel(String text, String label) { return Pattern.compile("(?i)^\\s*(?:" + label + ")\\s*[:#-]?\\s*$").matcher(text).matches(); }
    private static boolean plausibleName(String value) { return Verifier.present(value) && value.length() <= 180 && !MONEY_ONLY.matcher(value).matches() && !isSectionOrFieldLabel(value) && !Pattern.compile("(?i)^\\s*(?:address|gstin|vat\\s+id|tax\\s+id|email|phone|tel|mobile)\\b").matcher(value).find(); }
    private static boolean looksLikeAddress(String value) { return value.matches(".*\\d.*") || Pattern.compile("(?i)\\b(road|street|lane|avenue|ave|park|floor|suite|unit|block|building|district|city|state|postal|zip)\\b").matcher(value).find(); }
    private static boolean isLikelyIdentityNoise(String value) { return Pattern.compile("(?i)^\\s*(?:gstin|vat|tax id|email|phone|tel|mobile|invoice|date|due|currency|payment|ship to|item details)").matcher(value).find(); }
    private static boolean isSectionOrFieldLabel(String value) { return Pattern.compile("(?i)^\\s*(?:tax invoice|invoice|invoice number|invoice no\\.?|invoice date|due date|date|subtotal|sub total|discount|taxable|cgst|sgst|igst|vat|gst|grand total|total payable|amount due|currency|bill to|billed to|buyer|customer|ship to|payment details|bank / payment details|bank details|item details|notes|terms|authorized signatory)\\b.*").matcher(value).find(); }
    private static boolean isInvoiceSummaryLabel(String value) { return Pattern.compile("(?i)^\\s*(?:sub\\s*total|discount|taxable|cgst|sgst|igst|(?:total|grand total|amount due|balance due)|vat|gst)\\b").matcher(value).find(); }
    private static boolean looksLikeItemRow(String value) { return Pattern.compile("^\\s*\\d{1,3}[.)]?\\s+.+\\d.*$").matcher(value).find(); }
    private static String fold(String value) { return Normalizer.normalize(value == null ? "" : value.replace('\u00a0', ' '), Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim(); }
    private static String fieldValue(Invoice i, String field) { try { return (String) Invoice.class.getField(field).get(i); } catch (ReflectiveOperationException e) { return null; } }
}
