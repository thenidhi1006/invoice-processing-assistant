package org.cityfinance.invoice;

import java.util.*;

public class Invoice {
    public long id;
    public String vendorName, vendorAddress, vendorGstin, buyerName, buyerAddress, buyerGstin;
    public String invoiceNumber, invoiceDate, dueDate, purchaseOrderNumber, currency, taxRate, discountRate;
    public String subtotal, discount, taxableValue, cgst, sgst, igst, tax, shipping, grandTotal, paymentDetails;
    public String originalFileName, storedFileName, mimeType, status, extractionMessage, processingStage, documentSha256, createdAt, reviewedAt;
    public boolean clerkReviewed;
    /** True when the extraction attempt failed; a human may edit fields or retry the saved source. */
    public boolean extractionFailed;
    /** Set only on the response for a byte-identical upload; vendor/invoice duplicates remain validation advisories. */
    public boolean exactDocumentDuplicate;
    public Map<String, Evidence> evidence = new LinkedHashMap<>();
    public List<LineItem> lineItems = new ArrayList<>();
    public Verification verification;
    public Calculations calculations = new Calculations();
    public static class LineItem { public String id, description, hsnSac, quantity, unitPrice, amount, calculatedAmount, amountDiscrepancy; public Map<String, Evidence> evidence = new LinkedHashMap<>(); }
    public static class Calculations { public String lineSubtotal, taxableValue, taxAmount, grandTotal; }
    public static class Evidence {
        public int sourcePage;
        public String sourceText, confidence, method, verifiedValue;
        public boolean sourceVerified;
        public BoundingBox boundingBox;
    }
    public static class BoundingBox { public Double x, y, width, height; }
    public static class Verification { public List<Check> checks = new ArrayList<>(); }
    public static class Check { public String code, message; public boolean passed; public Check(){} public Check(String c,String m,boolean p){code=c;message=m;passed=p;} }
}
