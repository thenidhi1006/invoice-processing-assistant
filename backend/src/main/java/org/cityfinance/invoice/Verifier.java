package org.cityfinance.invoice;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.Month;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class Verifier {
    private static final BigDecimal TOLERANCE = new BigDecimal("0.02");
    private static final BigDecimal CENT = new BigDecimal("0.01");

    private Verifier() {}

    public static Invoice.Verification verify(Invoice invoice, boolean duplicate) {
        var result = new Invoice.Verification();
        boolean taxAvailable = amount(invoice.tax) != null || (validTaxStructure(invoice) && taxComponents(invoice) != null);
        boolean requiredFields = present(invoice.vendorName) && present(invoice.invoiceNumber) && present(invoice.invoiceDate)
                && present(invoice.currency) && present(invoice.subtotal) && taxAvailable && present(invoice.grandTotal);
        add(result, "required_fields", requiredFields
                ? "Vendor, invoice number, invoice date, currency, subtotal, tax amount or valid tax components, and grand total are present."
                : "One or more required fields are missing: vendor, invoice number, invoice date, currency, subtotal, tax amount or valid tax components, or grand total.", requiredFields);
        add(result, "dates", "Invoice and due dates are valid and in chronological order.", validDate(invoice.invoiceDate)
                && (!present(invoice.dueDate) || validDate(invoice.dueDate))
                && (!present(invoice.dueDate) || !present(invoice.invoiceDate) || !LocalDate.parse(invoice.dueDate).isBefore(LocalDate.parse(invoice.invoiceDate))));

        boolean amountValues = validOptionalAmounts(invoice);
        add(result, "amount_values", amountValues
                ? "Invoice monetary values contain valid non-negative amounts."
                : "One or more invoice monetary values are invalid or negative.", amountValues);

        if (invoice.lineItems != null) for (Invoice.LineItem line : invoice.lineItems) {
            if (line == null) continue;
            BigDecimal quantity = amount(line.quantity), price = amount(line.unitPrice), extracted = amount(line.amount);
            BigDecimal calculated = quantity == null || price == null ? null : quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
            line.calculatedAmount = calculated == null ? null : decimal(calculated);
            line.amountDiscrepancy = calculated == null || extracted == null ? null : decimal(extracted.subtract(calculated).setScale(2, RoundingMode.HALF_UP));
        }

        boolean hasLineItems = invoice.lineItems != null && !invoice.lineItems.isEmpty();
        // Line items are optional at invoice level: some valid invoices contain only
        // summary totals. When rows are present, every row must still reconcile.
        boolean lineMath = !hasLineItems || invoice.lineItems.stream().allMatch(Verifier::lineMathPasses);
        String lineMathMessage = hasLineItems
                ? "Each quantity multiplied by unit price matches its line amount (within 0.02)."
                : "No line items were supplied; line-item arithmetic is not applicable.";
        if (!lineMath && invoice.lineItems != null) {
            List<String> mismatches = new ArrayList<>();
            for (int index = 0; index < invoice.lineItems.size(); index++) {
                Invoice.LineItem line = invoice.lineItems.get(index);
                if (line != null && Verifier.present(line.calculatedAmount) && Verifier.present(line.amountDiscrepancy)
                        && !close(amount(line.calculatedAmount), amount(line.amount)))
                    mismatches.add("line " + (index + 1) + " extracted " + line.amount + ", calculated " + line.calculatedAmount + ", discrepancy " + line.amountDiscrepancy);
            }
            if (!mismatches.isEmpty()) lineMathMessage += " " + String.join("; ", mismatches) + ".";
        }
        add(result, "line_item_calculation", lineMathMessage, lineMath);

        BigDecimal lineSum = sumLines(invoice);
        add(result, "subtotal", hasLineItems
                        ? "Sum of line-item amounts matches the subtotal (within 0.02)."
                        : "No line items were supplied; subtotal could not be cross-checked against item rows.",
                !hasLineItems || lineSum != null && amount(invoice.subtotal) != null && close(lineSum, amount(invoice.subtotal)));

        BigDecimal calculatedTax = calculateTax(invoice);
        BigDecimal componentTax = taxComponents(invoice);
        boolean hasTaxComponents = present(invoice.cgst) || present(invoice.sgst) || present(invoice.igst);
        BigDecimal reportedTax = amount(invoice.tax);
        boolean taxPasses = hasTaxComponents
                ? componentTax != null && (reportedTax == null || close(componentTax, reportedTax))
                    && (!present(invoice.taxRate) || calculatedTax != null && close(calculatedTax, componentTax))
                : reportedTax != null && calculatedTax != null && close(calculatedTax, reportedTax);
        add(result, "tax_calculation", taxPasses
                ? (reportedTax == null ? "Java summed the reported tax components." : "Reported tax components and/or tax rate match the extracted total tax (within 0.02).")
                : "Tax components or the tax rate do not reconcile with the extracted total tax.", taxPasses);

        BigDecimal discount = present(invoice.discount) ? amount(invoice.discount) : BigDecimal.ZERO;
        BigDecimal subtotal = amount(invoice.subtotal);
        BigDecimal calculatedTaxable = subtotal == null || discount == null ? null : subtotal.subtract(discount).setScale(2, RoundingMode.HALF_UP);
        boolean discountPasses = !present(invoice.discountRate) || (subtotal != null && amount(invoice.discount) != null
                && amount(invoice.discountRate) != null
                && close(subtotal.multiply(amount(invoice.discountRate)).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP), amount(invoice.discount)));
        BigDecimal taxableWithShipping = calculatedTaxable == null || shippingAmount(invoice) == null
                ? null : calculatedTaxable.add(shippingAmount(invoice));
        boolean taxablePasses = !present(invoice.taxableValue) || (calculatedTaxable != null
                && (close(calculatedTaxable, amount(invoice.taxableValue))
                || taxableWithShipping != null && close(taxableWithShipping, amount(invoice.taxableValue))));
        add(result, "discount", discountPasses
                ? "Discount amount matches the printed discount rate when both are provided."
                : "Discount amount does not match the printed discount rate.", discountPasses);
        add(result, "taxable_value", taxablePasses
                ? "Taxable value matches subtotal less discount when those fields are provided."
                : "Taxable value does not match subtotal less discount.", taxablePasses);
        boolean taxTypeValid = validTaxStructure(invoice);
        add(result, "tax_component_structure", taxTypeValid
                ? "CGST/SGST or IGST tax components are reported consistently."
                : "IGST must not be combined with CGST/SGST, and CGST and SGST must be reported together.", taxTypeValid);

        if (invoice.calculations == null) invoice.calculations = new Invoice.Calculations();
        invoice.calculations.lineSubtotal = lineSum == null ? null : decimal(lineSum);
        invoice.calculations.taxableValue = calculatedTaxable == null ? null : decimal(calculatedTaxable);
        invoice.calculations.taxAmount = componentTax != null ? decimal(componentTax) : calculatedTax == null ? null : decimal(calculatedTax);

        BigDecimal shipping = shippingAmount(invoice);
        BigDecimal totalTax = reportedTax != null ? reportedTax : componentTax;
        BigDecimal calculatedGrandTotal = subtotal == null || totalTax == null || shipping == null || discount == null
                ? null : subtotal.subtract(discount).add(totalTax).add(shipping);
        invoice.calculations.grandTotal = calculatedGrandTotal == null ? null : decimal(calculatedGrandTotal);
        add(result, "grand_total", "Subtotal less discount, plus tax and shipping, matches the grand total (within 0.02).",
                calculatedGrandTotal != null && amount(invoice.grandTotal) != null
                        && close(calculatedGrandTotal, amount(invoice.grandTotal)));

        add(result, "duplicate", duplicate
                ? "A matching vendor and invoice number already exist. This is an advisory flag for clerk review, not an automatic rejection."
                : "No matching vendor and invoice number found.", !duplicate);
        List<String> evidenceFailures = evidenceFailures(invoice);
        boolean evidencePasses = evidenceFailures.isEmpty();
        add(result, "evidence", evidencePasses
                ? "Required invoice fields and every extracted value have high-confidence evidence verified against the source document."
                : "Source evidence requires review for: " + String.join(", ", evidenceFailures) + ".", evidencePasses);
        return result;
    }

    private static void add(Invoice.Verification v, String code, String message, boolean passed) {
        v.checks.add(new Invoice.Check(code, message, passed));
    }

    static boolean present(String value) { return value != null && !value.isBlank(); }
    private static boolean nonNegative(String value) {
        BigDecimal amount = amount(value);
        return amount != null && amount.signum() >= 0;
    }
    private static BigDecimal amount(String value) {
        if (!present(value)) return null;
        String numeric = value.trim().replace(",", "").replace("%", "").replaceAll("[\\p{Sc}\\s]", "");
        numeric = numeric.replaceAll("(?i)^(INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF)", "")
                .replaceAll("(?i)(INR|USD|EUR|GBP|JPY|CNY|CAD|AUD|SGD|AED|SAR|CHF)$", "").trim();
        try { return new BigDecimal(numeric); }
        catch (NumberFormatException e) { return null; }
    }
    private static boolean validOptionalAmounts(Invoice i) {
        for (String value : new String[]{i.subtotal, i.discount, i.taxableValue, i.cgst, i.sgst, i.igst, i.tax, i.shipping, i.grandTotal})
            if (present(value) && !nonNegative(value)) return false;
        return (!present(i.taxRate) || nonNegative(i.taxRate)) && (!present(i.discountRate) || nonNegative(i.discountRate));
    }
    private static BigDecimal shippingAmount(Invoice i) { return present(i.shipping) ? amount(i.shipping) : BigDecimal.ZERO; }
    private static BigDecimal taxComponents(Invoice i) {
        if (!present(i.cgst) && !present(i.sgst) && !present(i.igst)) return null;
        BigDecimal total = BigDecimal.ZERO;
        for (String value : new String[]{i.cgst, i.sgst, i.igst}) {
            if (present(value)) { BigDecimal component = amount(value); if (component == null) return null; total = total.add(component); }
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }
    private static boolean validTaxStructure(Invoice invoice) {
        boolean cgst = present(invoice.cgst), sgst = present(invoice.sgst), igst = present(invoice.igst);
        return igst ? !cgst && !sgst : cgst == sgst;
    }
    private static String decimal(BigDecimal value) { return value.setScale(2, RoundingMode.HALF_UP).toPlainString(); }
    private static boolean lineMathPasses(Invoice.LineItem line) {
        if (line == null || !present(line.description)) return false;
        BigDecimal quantity = amount(line.quantity), price = amount(line.unitPrice), lineAmount = amount(line.amount);
        if (quantity == null || price == null || lineAmount == null || quantity.signum() <= 0 || price.signum() < 0 || lineAmount.signum() < 0) return false;
        return close(quantity.multiply(price).setScale(2, RoundingMode.HALF_UP), lineAmount);
    }
    private static BigDecimal sumLines(Invoice invoice) {
        if (invoice.lineItems == null || invoice.lineItems.isEmpty()) return null;
        BigDecimal total = BigDecimal.ZERO;
        for (var line : invoice.lineItems) {
            if (line == null || amount(line.amount) == null) return null;
            total = total.add(amount(line.amount));
        }
        return total;
    }
    private static BigDecimal calculateTax(Invoice invoice) {
        BigDecimal subtotal = present(invoice.taxableValue) ? amount(invoice.taxableValue) : amount(invoice.subtotal);
        BigDecimal discount = present(invoice.discount) ? amount(invoice.discount) : BigDecimal.ZERO;
        BigDecimal rate = amount(invoice.taxRate);
        if (subtotal != null && !present(invoice.taxableValue) && discount != null) subtotal = subtotal.subtract(discount);
        if (subtotal == null || rate == null || rate.signum() < 0) return null;
        return subtotal.multiply(rate).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
    }
    private static boolean close(BigDecimal left, BigDecimal right) { return left.subtract(right).abs().compareTo(TOLERANCE) <= 0; }
    private static boolean validDate(String value) {
        try {
            if (!present(value)) return false;
            LocalDate date = LocalDate.parse(value);
            return !date.isBefore(LocalDate.of(1900, 1, 1)) && !date.isAfter(LocalDate.of(2200, 12, 31));
        } catch (DateTimeParseException e) { return false; }
    }
    private static List<String> evidenceFailures(Invoice invoice) {
        String[] fields = {"vendorName", "vendorAddress", "vendorGstin", "buyerName", "buyerAddress", "buyerGstin", "invoiceNumber", "invoiceDate", "dueDate", "purchaseOrderNumber", "currency", "subtotal", "discount", "discountRate", "taxableValue", "taxRate", "cgst", "sgst", "igst", "tax", "shipping", "grandTotal", "paymentDetails"};
        var failures = new LinkedHashSet<String>();
        for (String field : new String[]{"vendorName", "invoiceNumber", "invoiceDate", "currency", "subtotal", "grandTotal"}) {
            String value = fieldValue(invoice, field);
            if (!present(value) || !goodEvidence(invoice.evidence, field, value)) failures.add(field);
        }
        if (!present(invoice.tax) && taxComponents(invoice) == null) failures.add("tax or tax components");
        for (String field : fields) {
            String value = fieldValue(invoice, field);
            if (present(value) && !goodEvidence(invoice.evidence, field, value)) failures.add(field);
        }
        // Item rows are optional: validate evidence for every extracted row,
        // but do not fail an otherwise complete invoice solely because it has none.
        if (invoice.lineItems != null) for (int index = 0; index < invoice.lineItems.size(); index++) {
            var line = invoice.lineItems.get(index);
            if (line == null) { failures.add("lineItems[" + index + "]"); continue; }
            for (String field : new String[]{"description", "hsnSac", "quantity", "unitPrice", "amount"}) {
                String value = switch (field) { case "description" -> line.description; case "hsnSac" -> line.hsnSac; case "quantity" -> line.quantity; case "unitPrice" -> line.unitPrice; default -> line.amount; };
                if (present(value) && !goodEvidence(line.evidence, field, value)) failures.add("lineItems[" + index + "]." + field);
            }
        }
        return new ArrayList<>(failures);
    }
    private static String fieldValue(Invoice invoice, String field) {
        return switch (field) {
            case "vendorName" -> invoice.vendorName; case "vendorAddress" -> invoice.vendorAddress; case "vendorGstin" -> invoice.vendorGstin;
            case "buyerName" -> invoice.buyerName; case "buyerAddress" -> invoice.buyerAddress; case "buyerGstin" -> invoice.buyerGstin;
            case "invoiceNumber" -> invoice.invoiceNumber; case "invoiceDate" -> invoice.invoiceDate;
            case "dueDate" -> invoice.dueDate; case "purchaseOrderNumber" -> invoice.purchaseOrderNumber;
            case "currency" -> invoice.currency; case "subtotal" -> invoice.subtotal; case "discount" -> invoice.discount;
            case "discountRate" -> invoice.discountRate; case "taxableValue" -> invoice.taxableValue; case "taxRate" -> invoice.taxRate;
            case "cgst" -> invoice.cgst; case "sgst" -> invoice.sgst; case "igst" -> invoice.igst; case "tax" -> invoice.tax;
            case "shipping" -> invoice.shipping; case "paymentDetails" -> invoice.paymentDetails; default -> invoice.grandTotal;
        };
    }
    private static boolean goodEvidence(Map<String, Invoice.Evidence> evidence, String field, String currentValue) {
        if (evidence == null) return false;
        Invoice.Evidence item = evidence.get(field);
        return evidenceValid(item, currentValue);
    }
    static boolean evidenceValid(Invoice.Evidence item, String currentValue) {
        return item != null && item.sourcePage > 0 && present(item.sourceText) && item.sourceVerified
                && ("PDF_TEXT".equalsIgnoreCase(item.method) || "PDFBOX_LOCAL_FALLBACK".equalsIgnoreCase(item.method))
                && "high".equalsIgnoreCase(item.confidence) && sameValue(currentValue, item.verifiedValue)
                && sourceQuoteSupports(currentValue, item.sourceText);
    }
    static boolean sourceQuoteSupports(String value, String quote) {
        if (!present(value) || !present(quote)) return false;
        String normalizedValue = normalized(value);
        String normalizedQuote = normalized(quote);
        if (normalizedQuote.contains(normalizedValue)) return true;
        // PDF text extraction and model values may disagree on harmless printed
        // punctuation (for example, "No." versus "No" or comma-delimited
        // address text). Compare a punctuation-folded form as well, while still
        // requiring every letter and digit in the extracted value to occur in
        // the actual source quote.
        String foldedValue = punctuationFold(normalizedValue);
        if (!foldedValue.isEmpty() && punctuationFold(normalizedQuote).contains(foldedValue)) return true;
        if ("INR".equalsIgnoreCase(value.trim()) && (quote.codePoints().anyMatch(cp -> cp == 0x20B9) || normalized(quote).contains("rs."))) return true;
        BigDecimal expected = amount(value);
        if (expected != null) {
            var numbers = java.util.regex.Pattern.compile("(?<![A-Za-z])\\d[\\d,]*(?:\\.\\d+)?%?").matcher(quote);
            while (numbers.find()) {
                BigDecimal found = amount(numbers.group());
                if (found != null && found.compareTo(expected) == 0) return true;
            }
        }
        try {
            LocalDate expectedDate = LocalDate.parse(value);
            var namedDates = java.util.regex.Pattern.compile("(?i)\\b(?:(\\d{1,2})[- /]([A-Za-z]{3,9})[- /](\\d{4})|([A-Za-z]{3,9})\\s+(\\d{1,2}),?\\s+(\\d{4}))\\b").matcher(quote);
            while (namedDates.find()) {
                try {
                    boolean monthFirst = namedDates.group(4) != null;
                    int day = Integer.parseInt(namedDates.group(monthFirst ? 5 : 1));
                    String monthText = namedDates.group(monthFirst ? 4 : 2);
                    Month month = switch (monthText.substring(0, 3).toUpperCase(Locale.ROOT)) {
                        case "JAN" -> Month.JANUARY; case "FEB" -> Month.FEBRUARY; case "MAR" -> Month.MARCH;
                        case "APR" -> Month.APRIL; case "MAY" -> Month.MAY; case "JUN" -> Month.JUNE;
                        case "JUL" -> Month.JULY; case "AUG" -> Month.AUGUST; case "SEP" -> Month.SEPTEMBER;
                        case "OCT" -> Month.OCTOBER; case "NOV" -> Month.NOVEMBER; case "DEC" -> Month.DECEMBER;
                        default -> throw new IllegalArgumentException("Unknown month");
                    };
                    int year = Integer.parseInt(namedDates.group(monthFirst ? 6 : 3));
                    if (LocalDate.of(year, month, day).equals(expectedDate)) return true;
                } catch (RuntimeException ignored) { }
            }
            var numericDates = java.util.regex.Pattern.compile("(?i)\\b\\d{1,2}[/-]\\d{1,2}[/-]\\d{4}\\b").matcher(quote);
            while (numericDates.find()) {
                String candidate = numericDates.group().replace('/', '-');
                for (var formatter : java.util.List.of(java.time.format.DateTimeFormatter.ofPattern("d-M-uuuu", Locale.ROOT), java.time.format.DateTimeFormatter.ofPattern("M-d-uuuu", Locale.ROOT))) {
                    try { if (LocalDate.parse(candidate, formatter).equals(expectedDate)) return true; } catch (DateTimeParseException ignored) { }
                }
            }
        } catch (DateTimeParseException ignored) { }
        return false;
    }

    private static String punctuationFold(String value) {
        return java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC)
                .replaceAll("[\\p{Punct}\\p{IsPunctuation}]", " ")
                .replaceAll("\\s+", " ").trim();
    }
    private static boolean sameValue(String current, String extracted) {
        if (!present(extracted)) return false;
        BigDecimal currentNumber = amount(current), extractedNumber = amount(extracted);
        if (currentNumber != null && extractedNumber != null) return currentNumber.compareTo(extractedNumber) == 0;
        return normalized(current).equals(normalized(extracted));
    }
    public static String normalized(String value) { return value == null ? "" : value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT); }
    public static String status(Invoice.Verification verification) {
        boolean duplicate = verification.checks.stream().anyMatch(c -> c.code.equals("duplicate") && !c.passed);
        if (duplicate) return "DUPLICATE";
        return verification.checks.stream().allMatch(c -> c.passed) ? "READY" : "REVIEW";
    }
}
