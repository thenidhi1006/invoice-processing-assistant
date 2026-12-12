package org.cityfinance.invoice;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class LocalInvoiceParserTest {
    @Test void parsesLineItemRowsEvenWhenPdfTextHasNoTableHeader() {
        Invoice invoice = LocalInvoiceParser.parse(List.of("""
                NORTHSTAR OFFICE SUPPLIES
                Invoice Number: NS-42
                Paper reams 2 250.00 500.00
                Toner cartridges 1 1,200.00 1,200.00
                Subtotal: 1,700.00
                """));
        assertEquals(2, invoice.lineItems.size());
        assertEquals("Paper reams", invoice.lineItems.get(0).description);
        assertEquals("2", invoice.lineItems.get(0).quantity);
        assertEquals("500.00", invoice.lineItems.get(0).amount);
        assertEquals("Toner cartridges", invoice.lineItems.get(1).description);
        assertEquals("1200.00", invoice.lineItems.get(1).amount);
    }

    @Test void extractsOnlyLabeledValuesWithPageQuotesAndLeavesDerivedFieldsMissing() {
        List<String> pages = List.of("""
                SILVERLINE OFFICE SYSTEMS
                Invoice Number: SL-2026-0221
                Invoice Date: 12 December 2026
                Due Date: 27 December 2026
                Buyer: Orchid Learning Technologies Pvt. Ltd.
                Currency: INR
                Subtotal: INR 60,000.00
                Discount: INR 2,000.00
                Taxable Value: INR 58,000.00
                CGST (9%): INR 5,220.00
                SGST (9%): INR 5,220.00
                Grand Total: INR 68,440.00
                """);
        Invoice invoice = LocalInvoiceParser.parse(pages);
        assertEquals("SILVERLINE OFFICE SYSTEMS", invoice.vendorName);
        assertEquals("SL-2026-0221", invoice.invoiceNumber);
        assertEquals("2026-12-12", invoice.invoiceDate);
        assertEquals("2026-12-27", invoice.dueDate);
        assertEquals("Orchid Learning Technologies Pvt. Ltd.", invoice.buyerName);
        assertEquals("INR", invoice.currency);
        assertEquals("60000.00", invoice.subtotal);
        assertEquals("2000.00", invoice.discount);
        assertEquals("58000.00", invoice.taxableValue);
        assertEquals("5220.00", invoice.cgst);
        assertEquals("5220.00", invoice.sgst);
        assertEquals("68440.00", invoice.grandTotal);
        assertNull(invoice.tax, "No combined tax total was printed in this source text");
        for (String field : List.of("vendorName", "invoiceNumber", "invoiceDate", "dueDate", "buyerName", "currency", "subtotal", "discount", "taxableValue", "cgst", "sgst", "grandTotal")) {
            Invoice.Evidence evidence = invoice.evidence.get(field);
            assertNotNull(evidence, field);
            assertEquals(1, evidence.sourcePage);
            assertTrue(pages.getFirst().contains(evidence.sourceText));
            assertEquals("PDFBOX_LOCAL_FALLBACK", evidence.method);
        }
        assertEquals("high", invoice.evidence.get("vendorName").confidence,
                "An uppercase vendor masthead followed by invoice identity is strong document context.");
        invoice.verification = Verifier.verify(invoice, false);
        assertEquals("READY", Verifier.status(invoice.verification),
                invoice.verification.checks.stream().map(c -> c.code + "=" + c.passed + ": " + c.message).toList().toString());
    }

    @Test void parsesEuroVatPipeTableAndWrappedLabeledBlocks() {
        String page = """
                Meridian Works GmbH
                Supplier: Meridian Works GmbH
                Supplier Address: 12 Hafenstrasse, Unit 5
                Munich, Bavaria 80331
                Customer: Central Research Institute
                Customer Address: 4 Elm Lane
                Berlin, Germany 10115
                Invoice No: MW-26-014
                Invoice Date: 14 February 2026
                Due Date: 14 March 2026
                Currency: EUR
                Description | Qty | Unit Price | Amount
                Precision spindle | 2 | EUR 500.00 | EUR 1,000.00
                Sub-total: EUR 1,000.00
                Discount: EUR 100.00
                Discount Rate: 10%
                Taxable Amount: EUR 900.00
                VAT Rate: 20%
                VAT Amount: EUR 180.00
                Shipping Fee: EUR 30.00
                Total Due: EUR 1,110.00
                Payment Details
                Bank: Example European Bank
                Account: DE02120300000000202051
                Notes: Sample invoice
                """;
        Invoice invoice = LocalInvoiceParser.parse(List.of(page));
        assertEquals("Meridian Works GmbH", invoice.vendorName);
        assertEquals("12 Hafenstrasse, Unit 5\nMunich, Bavaria 80331", invoice.vendorAddress);
        assertEquals("Central Research Institute", invoice.buyerName);
        assertEquals("4 Elm Lane\nBerlin, Germany 10115", invoice.buyerAddress);
        assertEquals("MW-26-014", invoice.invoiceNumber);
        assertEquals("2026-02-14", invoice.invoiceDate);
        assertEquals("2026-03-14", invoice.dueDate);
        assertEquals("EUR", invoice.currency);
        assertEquals("1000.00", invoice.subtotal);
        assertEquals("100.00", invoice.discount);
        assertEquals("10", invoice.discountRate);
        assertEquals("900.00", invoice.taxableValue);
        assertEquals("20", invoice.taxRate);
        assertEquals("180.00", invoice.tax);
        assertEquals("30.00", invoice.shipping);
        assertEquals("1110.00", invoice.grandTotal);
        assertEquals("Bank: Example European Bank\nAccount: DE02120300000000202051", invoice.paymentDetails);
        assertEquals(1, invoice.lineItems.size());
        assertEquals("Precision spindle", invoice.lineItems.getFirst().description);
        assertEquals("2", invoice.lineItems.getFirst().quantity);
        assertEquals("500.00", invoice.lineItems.getFirst().unitPrice);
        assertEquals("1000.00", invoice.lineItems.getFirst().amount);
        for (var entry : invoice.evidence.entrySet()) {
            assertTrue(page.contains(entry.getValue().sourceText), entry.getKey() + " quote must be in the PDF text");
            assertEquals(1, entry.getValue().sourcePage);
            assertEquals("PDFBOX_LOCAL_FALLBACK", entry.getValue().method);
        }
        invoice.verification = Verifier.verify(invoice, false);
        assertEquals("READY", Verifier.status(invoice.verification), invoice.verification.checks.stream().map(c -> c.code + "=" + c.passed + ":" + c.message).toList().toString());
    }

    @Test void parsesDollarWhitespaceTableAndIgstWithoutGuessingNumericDates() {
        String page = """
                Vendor: Pacific Data Inc
                Vendor Address: 100 Market Street
                San Francisco CA 94105
                Bill To: City Library
                Buyer Address: 10 Bay Road
                Invoice #: PDI-2026-99
                Invoice Date: 01/14/2026
                Due Date: 02/13/2026
                Currency: USD
                Item Description       Qty       Unit Price       Line Total
                Cloud service plan       2       750.00       1,500.00
                Net Amount: $1,500.00
                Discount: $50.00
                Taxable Value: $1,450.00
                IGST Rate: 18%
                IGST Amount: $261.00
                Delivery Fee: $20.00
                Invoice Total: $1,731.00
                """;
        Invoice invoice = LocalInvoiceParser.parse(List.of(page));
        assertEquals("Pacific Data Inc", invoice.vendorName);
        assertEquals("100 Market Street\nSan Francisco CA 94105", invoice.vendorAddress);
        assertEquals("City Library", invoice.buyerName);
        assertEquals("10 Bay Road", invoice.buyerAddress);
        assertEquals("PDI-2026-99", invoice.invoiceNumber);
        assertEquals("2026-01-14", invoice.invoiceDate);
        assertEquals("2026-02-13", invoice.dueDate);
        assertEquals("USD", invoice.currency);
        assertEquals("1500.00", invoice.subtotal);
        assertEquals("50.00", invoice.discount);
        assertEquals("1450.00", invoice.taxableValue);
        assertEquals("18", invoice.taxRate);
        assertEquals("261.00", invoice.igst);
        assertNull(invoice.tax, "The source reports IGST; do not invent a separate total-tax field.");
        assertEquals("20.00", invoice.shipping);
        assertEquals("1731.00", invoice.grandTotal);
        assertEquals(1, invoice.lineItems.size());
        assertEquals("Cloud service plan", invoice.lineItems.getFirst().description);
        invoice.verification = Verifier.verify(invoice, false);
        assertEquals("READY", Verifier.status(invoice.verification), invoice.verification.checks.stream().map(c -> c.code + "=" + c.passed + ":" + c.message).toList().toString());

        Invoice ambiguousDate = LocalInvoiceParser.parse(List.of("Invoice Date: 01/02/2026"));
        assertNull(ambiguousDate.invoiceDate, "Ambiguous numeric dates are left missing for human review.");
    }
}
