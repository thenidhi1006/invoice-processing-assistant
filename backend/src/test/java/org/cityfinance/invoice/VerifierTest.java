package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class VerifierTest {
    private Invoice sample() {
        Invoice invoice = new Invoice();
        invoice.vendorName = "NORTHSTAR OFFICE SUPPLIES";
        invoice.vendorGstin = "29AABCN1234F1Z5";
        invoice.invoiceNumber = "NS-2026-1048";
        invoice.invoiceDate = "2026-12-08";
        invoice.dueDate = "2027-01-07";
        invoice.purchaseOrderNumber = "PO-CC-7781";
        invoice.currency = "INR";
        invoice.subtotal = "22000.00";
        invoice.taxRate = "18";
        invoice.tax = "3960.00";
        invoice.grandTotal = "25960.00";
        invoice.evidence.put("vendorName", evidence(invoice.vendorName)); invoice.evidence.put("vendorGstin", evidence(invoice.vendorGstin));
        invoice.evidence.put("invoiceNumber", evidence(invoice.invoiceNumber)); invoice.evidence.put("invoiceDate", evidence(invoice.invoiceDate));
        invoice.evidence.put("dueDate", evidence(invoice.dueDate)); invoice.evidence.put("purchaseOrderNumber", evidence(invoice.purchaseOrderNumber));
        invoice.evidence.put("currency", evidence(invoice.currency)); invoice.evidence.put("subtotal", evidence(invoice.subtotal));
        invoice.evidence.put("taxRate", evidence(invoice.taxRate)); invoice.evidence.put("tax", evidence(invoice.tax)); invoice.evidence.put("grandTotal", evidence(invoice.grandTotal));
        addLine(invoice, "A4 copier paper - 80 GSM (ream)", "40", "250.00", "10000.00");
        addLine(invoice, "Black toner cartridge - Model TN-240", "6", "1500.00", "9000.00");
        addLine(invoice, "Desk organiser - metal", "10", "300.00", "3000.00");
        return invoice;
    }
    private void addLine(Invoice invoice, String description, String quantity, String unitPrice, String amount) {
        Invoice.LineItem line = new Invoice.LineItem();
        line.id = "line-" + invoice.lineItems.size(); line.description = description; line.quantity = quantity; line.unitPrice = unitPrice; line.amount = amount;
        line.evidence.put("description", evidence(description)); line.evidence.put("quantity", evidence(quantity));
        line.evidence.put("unitPrice", evidence(unitPrice)); line.evidence.put("amount", evidence(amount));
        invoice.lineItems.add(line);
    }
    private Invoice.Evidence evidence(String text) {
        Invoice.Evidence evidence = new Invoice.Evidence(); evidence.sourcePage = 1; evidence.sourceText = text;
        evidence.confidence = "high"; evidence.sourceVerified = true; evidence.method = "PDF_TEXT"; evidence.verifiedValue = text; return evidence;
    }
    private boolean passed(Invoice invoice, String code) {
        return invoice.verification.checks.stream().filter(check -> check.code.equals(code)).findFirst().orElseThrow().passed;
    }

    @Test void sampleInvoiceCalculationsAndEvidencePass() {
        Invoice invoice = sample(); invoice.verification = Verifier.verify(invoice, false);
        assertEquals(3, invoice.lineItems.size());
        assertTrue(passed(invoice, "line_item_calculation"));
        assertTrue(passed(invoice, "subtotal"));
        assertTrue(passed(invoice, "tax_calculation"));
        assertTrue(passed(invoice, "grand_total"));
        assertTrue(passed(invoice, "evidence"));
        assertEquals("READY", Verifier.status(invoice.verification));
    }
    @Test void arithmeticMismatchNeedsHumanReview() {
        Invoice invoice = sample(); invoice.grandTotal = "26000.00"; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "grand_total")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void shippingIsIncludedInGrandTotalCalculationAndEvidence() {
        Invoice invoice = sample();
        invoice.shipping = "18.00";
        invoice.grandTotal = "25978.00";
        invoice.evidence.put("grandTotal", evidence(invoice.grandTotal));
        invoice.evidence.put("shipping", evidence(invoice.shipping));
        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "grand_total"));
        assertTrue(passed(invoice, "evidence"));
    }
    @Test void discountsTaxComponentsAndCalculatedValuesReconcileIndependently() {
        Invoice invoice = sample();
        invoice.discount = "1100.00"; invoice.discountRate = "5"; invoice.taxableValue = "20900.00";
        invoice.cgst = "1881.00"; invoice.sgst = "1881.00"; invoice.tax = "3762.00";
        invoice.shipping = "18.00"; invoice.grandTotal = "24680.00";
        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "discount"));
        assertTrue(passed(invoice, "taxable_value"));
        assertTrue(passed(invoice, "tax_calculation"));
        assertTrue(passed(invoice, "tax_component_structure"));
        assertTrue(passed(invoice, "grand_total"));
        assertEquals("20900.00", invoice.calculations.taxableValue);
        assertEquals("3762.00", invoice.calculations.taxAmount);
        assertEquals("24680.00", invoice.calculations.grandTotal);
        assertEquals("1100.00", invoice.discount, "validation must not overwrite extracted values");
    }
    @Test void silverlineTaxComponentsSatisfyRequiredTaxAndCalculateGrandTotalWithoutTaxField() {
        Invoice invoice = sample();
        invoice.vendorName = "Silverline Office Systems";
        invoice.invoiceNumber = "SL-2026-0221";
        invoice.invoiceDate = "2026-12-12";
        invoice.dueDate = null; invoice.vendorGstin = null; invoice.purchaseOrderNumber = null;
        invoice.currency = "INR";
        invoice.subtotal = "60000.00"; invoice.discount = "2000.00"; invoice.taxableValue = "58000.00";
        invoice.cgst = "5220.00"; invoice.sgst = "5220.00"; invoice.tax = null; invoice.taxRate = null;
        invoice.grandTotal = "68440.00";
        invoice.evidence.clear();
        addInvoiceEvidence(invoice, "vendorName", invoice.vendorName, "Vendor: Silverline Office Systems");
        addInvoiceEvidence(invoice, "invoiceNumber", invoice.invoiceNumber, "Invoice Number: SL-2026-0221");
        addInvoiceEvidence(invoice, "invoiceDate", invoice.invoiceDate, "Invoice Date: 12 December 2026");
        addInvoiceEvidence(invoice, "currency", invoice.currency, "Currency: INR");
        addInvoiceEvidence(invoice, "subtotal", invoice.subtotal, "Subtotal: INR 60,000.00");
        addInvoiceEvidence(invoice, "discount", invoice.discount, "Discount: INR 2,000.00");
        addInvoiceEvidence(invoice, "taxableValue", invoice.taxableValue, "Taxable Value: INR 58,000.00");
        addInvoiceEvidence(invoice, "cgst", invoice.cgst, "CGST: INR 5,220.00");
        addInvoiceEvidence(invoice, "sgst", invoice.sgst, "SGST: INR 5,220.00");
        addInvoiceEvidence(invoice, "grandTotal", invoice.grandTotal, "Grand Total: INR 68,440.00");
        invoice.lineItems.clear();
        addLine(invoice, "Office paper", "1", "30000.00", "30000.00");
        addLine(invoice, "Toner cartridges", "1", "20000.00", "20000.00");
        addLine(invoice, "Desk supplies", "1", "10000.00", "10000.00");

        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "required_fields"));
        assertTrue(passed(invoice, "line_item_calculation"));
        assertTrue(passed(invoice, "subtotal"));
        assertTrue(passed(invoice, "tax_calculation"));
        assertTrue(passed(invoice, "grand_total"));
        assertTrue(passed(invoice, "evidence"));
        assertEquals("10440.00", invoice.calculations.taxAmount);
        assertEquals("68440.00", invoice.calculations.grandTotal);
        assertNull(invoice.tax, "The calculated tax must not be written back as extracted invoice data");
        assertEquals("READY", Verifier.status(invoice.verification));
    }
    @Test void lineAmountMismatchNeedsHumanReview() {
        Invoice invoice = sample(); invoice.lineItems.get(0).amount = "10001.00"; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "line_item_calculation")); assertEquals("REVIEW", Verifier.status(invoice.verification));
        assertEquals("10000.00", invoice.lineItems.get(0).calculatedAmount);
        assertEquals("1.00", invoice.lineItems.get(0).amountDiscrepancy);
        assertTrue(invoice.verification.checks.stream().filter(check -> "line_item_calculation".equals(check.code)).findFirst().orElseThrow()
                .message.contains("extracted 10001.00, calculated 10000.00, discrepancy 1.00"));
    }
    @Test void monetaryChecksAcceptCurrencySymbolsAndGroupedAmounts() {
        Invoice invoice = sample();
        invoice.subtotal = "₹22,000.00";
        invoice.tax = "INR 3,960.00";
        invoice.grandTotal = "₹25,960.00";
        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "amount_values"));
        assertTrue(passed(invoice, "tax_calculation"));
        assertTrue(passed(invoice, "grand_total"));
    }
    @Test void taxMismatchNeedsHumanReview() {
        Invoice invoice = sample(); invoice.tax = "3900.00"; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "tax_calculation")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void taxComponentsMustAlsoAgreeWithPrintedTaxRate() {
        Invoice invoice = sample();
        invoice.cgst = "1980.00"; invoice.sgst = "1980.00"; invoice.taxRate = "20";
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "tax_calculation"));
        assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void absentOptionalChargesAndRatesAreNotRequiredEvidence() {
        Invoice invoice = sample();
        invoice.taxRate = null; invoice.discountRate = null; invoice.shipping = null;
        invoice.evidence.remove("taxRate");
        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "discount"));
        assertTrue(passed(invoice, "evidence"));
        assertFalse(passed(invoice, "tax_calculation"), "Without printed rate/components Java cannot independently verify tax.");
    }
    @Test void missingRequiredFieldsNeedsHumanReview() {
        Invoice invoice = sample(); invoice.vendorName = null; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "required_fields")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void missingEvidenceNeedsHumanReview() {
        Invoice invoice = sample(); invoice.evidence.remove("grandTotal"); invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "evidence")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void missingEvidenceRemainsFlaggedAndPreventsReadyStatus() {
        Invoice invoice = silverlineWithoutEvidence();
        invoice.verification = Verifier.verify(invoice, false);
        assertTrue(passed(invoice, "required_fields"));
        assertTrue(passed(invoice, "tax_calculation"));
        assertTrue(passed(invoice, "grand_total"));
        assertFalse(passed(invoice, "evidence"));
        assertEquals("REVIEW", Verifier.status(invoice.verification));
        assertTrue(invoice.verification.checks.stream().filter(c -> c.code.equals("evidence")).findFirst().orElseThrow().message.contains("vendorName"));
    }
    @Test void sourceQuoteMustSupportItsExtractedValue() {
        Invoice invoice = sample(); invoice.evidence.get("grandTotal").sourceText = "Subtotal INR 22,000.00";
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "evidence")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void emptyEvidenceCannotBeReportedAsVerified() {
        Invoice invoice = sample(); invoice.evidence.clear(); invoice.lineItems.forEach(line -> line.evidence.clear());
        invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "evidence")); assertEquals("REVIEW", Verifier.status(invoice.verification));
        assertTrue(invoice.verification.checks.stream().filter(check -> check.code.equals("evidence")).findFirst().orElseThrow().message.contains("vendorName"));
    }
    @Test void mediumConfidenceNeedsHumanReview() {
        Invoice invoice = sample(); invoice.evidence.get("grandTotal").confidence = "medium"; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "evidence")); assertEquals("REVIEW", Verifier.status(invoice.verification));
    }
    @Test void imageEvidenceCannotPassAsVerifiedPdfText() {
        Invoice.Evidence imageEvidence = evidence("Grand Total 68440.00");
        imageEvidence.method = "AI_IMAGE_QUOTE";
        assertFalse(Verifier.evidenceValid(imageEvidence, "68440.00"));
    }
    @Test void rupeeSymbolSourceEvidenceSupportsINRCurrencyCode() {
        Invoice.Evidence item = evidence("INR");
        item.sourceText = "₹";
        assertTrue(Verifier.evidenceValid(item, "INR"));
    }
    @Test void spelledOutMonthDateEvidenceSupportsIsoDates() {
        Invoice.Evidence item = evidence("2026-12-11");
        item.sourceText = "Invoice Date: 11 December 2026";
        assertTrue(Verifier.evidenceValid(item, "2026-12-11"));
        Invoice.Evidence due = evidence("2027-01-07");
        due.sourceText = "Due Date: January 7, 2027";
        assertTrue(Verifier.evidenceValid(due, "2027-01-07"));
    }
    @Test void malformedSpelledOutDatesFailEvidenceWithoutCrashingValidation() {
        Invoice.Evidence item = evidence("2026-12-11");
        item.sourceText = "Invoice Date: 32 December 2026";
        assertFalse(Verifier.evidenceValid(item, "2026-12-11"));
    }
    @Test void duplicateTakesPriority() {
        Invoice invoice = sample(); invoice.verification = Verifier.verify(invoice, true);
        assertEquals("DUPLICATE", Verifier.status(invoice.verification));
    }
    @Test void dateBeforeInvoiceDateNeedsHumanReview() {
        Invoice invoice = sample(); invoice.dueDate = "2026-12-01"; invoice.verification = Verifier.verify(invoice, false);
        assertFalse(passed(invoice, "dates"));
    }

    private Invoice silverlineWithoutEvidence() {
        Invoice invoice = sample(); invoice.vendorName="Silverline Office Systems"; invoice.invoiceNumber="SL-2026-0221";
        invoice.invoiceDate="2026-12-12"; invoice.dueDate=null; invoice.vendorGstin=null; invoice.purchaseOrderNumber=null;
        invoice.currency="INR"; invoice.subtotal="60000.00"; invoice.discount="2000.00";
        invoice.taxableValue="58000.00"; invoice.cgst="5220.00"; invoice.sgst="5220.00"; invoice.tax=null;
        invoice.taxRate=null; invoice.grandTotal="68440.00";
        invoice.lineItems.clear(); addLine(invoice,"Office paper","1","30000.00","30000.00");
        addLine(invoice,"Toner cartridges","1","20000.00","20000.00"); addLine(invoice,"Desk supplies","1","10000.00","10000.00");
        invoice.evidence.clear();
        for (Invoice.LineItem line : invoice.lineItems) line.evidence.clear();
        return invoice;
    }

    private void addInvoiceEvidence(Invoice invoice, String field, String value, String quote) {
        Invoice.Evidence item = evidence(value); item.sourceText=quote; invoice.evidence.put(field,item);
    }
}
