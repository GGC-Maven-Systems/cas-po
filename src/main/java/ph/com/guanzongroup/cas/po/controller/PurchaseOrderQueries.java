package ph.com.guanzongroup.cas.po.controller;

import java.util.StringJoiner;
import org.guanzon.appdriver.base.SQLUtil;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStatus;

/**
 * The Purchase Order controller SQL in one place.
 *
 * <p>
 * Base queries here; the controllers add their filters with
 * {@code MiscUtil.addCondition} and the status helpers below. Values are
 * always quoted with {@link SQLUtil#toSQL(Object)}. (The validator and
 * {@link PurchaseOrderAudit} keep their own few queries next to the rules that
 * use them.)</p>
 */
public final class PurchaseOrderQueries {

    private PurchaseOrderQueries() {
    }

    // =====================================================================
    // Status filters
    // =====================================================================
    /**
     * "col = '1'" or "col IN ('1', '5')" for a string of one-character status
     * codes; empty when fsCodes is empty.
     */
    public static String statusIn(String fsColumn, String fsCodes) {
        if (fsCodes == null || fsCodes.isEmpty()) {
            return "";
        }
        if (fsCodes.length() == 1) {
            return fsColumn + " = " + SQLUtil.toSQL(fsCodes);
        }
        return fsColumn + " IN (" + quoteEach(fsCodes) + ")";
    }

    /**
     * Status filter that also matches the pending letters (64 + code) of
     * fsPendingCodes: "( col IN (...) OR (ASCII(col) - 64) IN (...) )".
     * Empty when fsCodes is empty.
     */
    public static String statusOrPending(String fsColumn, String fsCodes, String fsPendingCodes) {
        if (fsCodes == null || fsCodes.isEmpty()) {
            return "";
        }
        String lsPending = fsPendingCodes == null || fsPendingCodes.isEmpty()
                ? ""
                : " OR (ASCII(" + fsColumn + ") - 64) IN (" + quoteEach(fsPendingCodes) + ")";
        return "( " + statusIn(fsColumn, fsCodes) + lsPending + " )";
    }

    private static String quoteEach(String fsCodes) {
        StringJoiner loList = new StringJoiner(", ");
        for (char lcCode : fsCodes.toCharArray()) {
            loList.add(SQLUtil.toSQL(Character.toString(lcCode)));
        }
        return loList.toString();
    }

    // =====================================================================
    // Purchase orders
    // =====================================================================
    /** Browse dialog (SearchTransaction). */
    public static String browse() {
        return "SELECT"
                + "  a.sTransNox"
                + ", a.dTransact"
                + ", b.sDescript"
                + ", c.sCompnyNm"
                + ", e.sCompnyNm"
                + ", f.sDescript"
                + ", a.sBranchCd"
                + ", a.sReferNox"
                + " FROM PO_Master a"
                + " LEFT JOIN Industry b ON a.sIndstCdx = b.sIndstCdx"
                + " LEFT JOIN Company c ON c.sCompnyID = a.sCompnyID"
                + " LEFT JOIN Client_Master e ON a.sSupplier = e.sClientID"
                + " JOIN Category f ON a.sCategrCd = f.sCategrCd";
    }

    /** Purchase order list (getPurchaseOrder / getConfirmedPurchaseOrder). */
    public static String purchaseOrderList() {
        return "SELECT"
                + "  a.sTransNox"
                + ", c.sBranchNm"
                + ", a.sBranchCd"
                + ", a.dTransact"
                + ", a.cTranStat"
                + ", e.sCompnyNm"
                + " FROM PO_Master a"
                + " LEFT JOIN Branch c ON a.sBranchCd = c.sBranchCd"
                + " LEFT JOIN Client_Master e ON e.sClientID = a.sSupplier";
    }

    /** Most recent earlier status of a purchase order (RevertStatus). */
    public static String previousStatus(String fsTransNo, String fsTable, String fsCurrentStatus) {
        return "SELECT cRefrStat"
                + " FROM Transaction_Status_History"
                + " WHERE sSourceNo = " + SQLUtil.toSQL(fsTransNo)
                + " AND sTableNme = " + SQLUtil.toSQL(fsTable)
                + " AND cRefrStat <> " + SQLUtil.toSQL(fsCurrentStatus)
                + " ORDER BY sTransNox DESC LIMIT 1";
    }

    /** Saved detail lines of a purchase order, in entry order (returned-PO check). */
    public static String savedLines(String fsTransNo) {
        return "SELECT sStockIDx, nQuantity"
                + " FROM PO_Detail"
                + " WHERE sTransNox = " + SQLUtil.toSQL(fsTransNo)
                + " ORDER BY nEntryNox";
    }

    /** Inventory type of an industry + category. */
    public static String inventoryType(String fsIndustryId, String fsCategoryCode) {
        return "SELECT a.sInvTypCd"
                + " FROM Category a"
                + " WHERE a.sIndstCdx = " + SQLUtil.toSQL(fsIndustryId)
                + " AND a.sCategrCd = " + SQLUtil.toSQL(fsCategoryCode);
    }

    // =====================================================================
    // Source documents
    // =====================================================================
    /** Stock requests that can be ordered (part 1 of the source list). */
    public static String stockRequestSources() {
        return "SELECT"
                + "  a.sTransNox AS sTransNox"
                + ", e.sBranchNm AS sBranchNm"
                + ", a.sBranchCd"
                + ", a.cTranStat"
                + ", a.dTransact AS dTransact"
                + ", a.sReferNox"
                + ", a.sIndstCdx"
                + ", COUNT(DISTINCT b.sStockIDx) AS total_details"
                + ", SUM(b.nApproved - (b.nIssueQty + b.nOrderQty)) AS total_request"
                + ", " + SQLUtil.toSQL(PurchaseOrderStatus.SourceCode.STOCKREQUEST) + " AS request_type"
                + " FROM Inv_Stock_Request_Master a"
                + " LEFT JOIN Inv_Stock_Request_Detail b ON a.sTransNox = b.sTransNox"
                + " LEFT JOIN Inventory c ON b.sStockIDx = c.sStockIDx"
                + " LEFT JOIN Branch e ON a.sBranchCd = e.sBranchCd"
                + " LEFT JOIN Inv_Supplier g ON g.sStockIDx = c.sStockIDx";
    }

    /** Approved PO quotations (part 2 of the source list). */
    public static String quotationSources() {
        return "SELECT"
                + "  a.sTransNox AS sTransNox"
                + ", e.sBranchNm AS sBranchNm"
                + ", a.sBranchCd"
                + ", a.cTranStat"
                + ", a.dTransact AS dTransact"
                + ", a.sReferNox"
                + ", a.sIndstCdx"
                + ", COUNT(DISTINCT b.sStockIDx) AS total_details"
                + ", SUM(b.nQuantity) AS total_request"
                + ", " + SQLUtil.toSQL(PurchaseOrderStatus.SourceCode.POQUOTATION) + " AS request_type"
                + " FROM PO_Quotation_Master a"
                + " LEFT JOIN PO_Quotation_Detail b ON a.sTransNox = b.sTransNox"
                + " LEFT JOIN Branch e ON a.sBranchCd = e.sBranchCd";
    }

    /** Items of confirmed stock requests that match the PO (addStockRequestOrdersToPODetail). */
    public static String stockRequestItems() {
        return "SELECT b.sStockIDx"
                + " FROM Inv_Stock_Request_Master a"
                + " LEFT JOIN Branch e ON a.sBranchCd = e.sBranchCd"
                + " LEFT JOIN Inv_Stock_Request_Detail b ON a.sTransNox = b.sTransNox"
                + " LEFT JOIN Inventory c ON b.sStockIDx = c.sStockIDx"
                + " LEFT JOIN Inv_Supplier g ON g.sStockIDx = c.sStockIDx"
                + " LEFT JOIN Category h ON h.sCategrCd = c.sCategCd1";
    }

    /**
     * Total quantity already ordered for one source document item by confirmed
     * or approved purchase orders (optionally excluding one PO).
     */
    public static String orderedQuantity(String fsSourceNo, String fsStockId, String fsSourceCode, String fsExcludeTransNo) {
        return "SELECT IFNULL(SUM(b.nQuantity), 0) AS nQuantity"
                + " FROM PO_Master a"
                + " JOIN PO_Detail b ON b.sTransNox = a.sTransNox"
                + " WHERE b.sSourceNo = " + SQLUtil.toSQL(fsSourceNo)
                + " AND b.sStockIDx = " + SQLUtil.toSQL(fsStockId)
                + " AND b.sSourceCd = " + SQLUtil.toSQL(fsSourceCode)
                + " AND " + statusOrPending("a.cTranStat",
                PurchaseOrderStatus.CONFIRMED + PurchaseOrderStatus.APPROVED
                        + PurchaseOrderStatus.POSTED + "6", // 6 = Paid
                PurchaseOrderStatus.APPROVED)
                + (fsExcludeTransNo == null ? "" : " AND a.sTransNox <> " + SQLUtil.toSQL(fsExcludeTransNo));
    }

    // =====================================================================
    // Reports
    // =====================================================================
    /** Summary report (one row per PO). Filters use alias a = PO_Master. */
    public static String summaryReport() {
        return "SELECT DISTINCT"
                + "  g.sCompnyNm AS Supplier"
                + ", c.sBranchNm AS Destination"
                + ", d.sBranchNm AS Branch"
                + ", a.sTransNox"
                + ", a.sReferNox"
                + ", a.dTransact"
                + ", e.sDescript AS Category"
                + ", f.sDescript AS Term"
                + ", a.nTranTotl"
                + ", a.cTranStat"
                + " FROM PO_Master a"
                + " LEFT JOIN AP_Client_Master b ON a.sSupplier = b.sClientID"
                + " LEFT JOIN Branch c ON a.sDestinat = c.sBranchCd"
                + " LEFT JOIN Branch d ON a.sBranchCd = d.sBranchCd"
                + " LEFT JOIN Category e ON a.sCategrCd = e.sCategrCd"
                + " LEFT JOIN Term f ON a.sTermCode = f.sTermCode"
                + " LEFT JOIN Client_Master g ON b.sClientID = g.sClientID";
    }

    /** Detailed report (one row per PO line). Filters use alias b = PO_Master, a = PO_Detail. */
    public static String detailedReport() {
        return "SELECT DISTINCT"
                + "  h.sCompnyNm AS Supplier"
                + ", d.sBranchNm AS Destination"
                + ", b.sTransNox"
                + ", b.dTransact"
                + ", j.sDescript AS Brand"
                + ", k.sModelCde AS ModelCode"
                + ", k.sDescript AS ModelName"
                + ", l.sDescript AS Color"
                + ", a.nQuantity"
                + ", a.nReceived"
                + ", a.nCancelld"
                + ", i.nUnitPrce"
                + ", i.sBarCodex"
                + ", i.sDescript AS Description"
                + ", ROUND(a.nQuantity * i.nUnitPrce, 4) AS Total"
                + " FROM PO_Detail a"
                + " LEFT JOIN PO_Master b ON a.sTransNox = b.sTransNox"
                + " LEFT JOIN AP_Client_Master c ON b.sSupplier = c.sClientID"
                + " LEFT JOIN Branch d ON b.sDestinat = d.sBranchCd"
                + " LEFT JOIN Client_Master h ON c.sClientID = h.sClientID"
                + " LEFT JOIN Inventory i ON a.sStockIDx = i.sStockIDx"
                + " LEFT JOIN Brand j ON i.sBrandIDx = j.sBrandIDx"
                + " LEFT JOIN Model k ON i.sModelIDx = k.sModelIDx"
                + " LEFT JOIN Color l ON i.sColorIDx = l.sColorIDx";
    }


    // =====================================================================
    // Supplier email
    // =====================================================================
    /** All email addresses of a supplier, active and inactive. */
    public static String supplierEmails(String fsClientID) {
        return "SELECT sEMailAdd"
                + " FROM Supplier_Email"
                + " WHERE sClientID = " + SQLUtil.toSQL(fsClientID)
                + " ORDER BY nEntryNox, sEMailAdd";
    }

    /** Record status of one email address of a supplier; no row when not found. */
    public static String supplierEmail(String fsClientID, String fsEmail) {
        return "SELECT cRecdStat"
                + " FROM Supplier_Email"
                + " WHERE sClientID = " + SQLUtil.toSQL(fsClientID)
                + " AND sEMailAdd = " + SQLUtil.toSQL(fsEmail);
    }

    /** Entry number for the next email address of a supplier. */
    public static String nextSupplierEmailEntry(String fsClientID) {
        return "SELECT IFNULL(MAX(nEntryNox), 0) + 1 AS nEntryNox"
                + " FROM Supplier_Email"
                + " WHERE sClientID = " + SQLUtil.toSQL(fsClientID);
    }

    /**
     * Activates or deactivates one email address. Both the supplier and the
     * address are filtered, because a supplier has many rows.
     */
    public static String updateSupplierEmailStatus(String fsClientID, String fsEmail, String fsStatus,
                                                   String fsUserID, java.util.Date fdModified) {
        return "UPDATE Supplier_Email SET"
                + "  cRecdStat = " + SQLUtil.toSQL(fsStatus)
                + ", sModified = " + SQLUtil.toSQL(fsUserID)
                + ", dModified = " + SQLUtil.toSQL(fdModified)
                + " WHERE sClientID = " + SQLUtil.toSQL(fsClientID)
                + " AND sEMailAdd = " + SQLUtil.toSQL(fsEmail);
    }

    /** Email record already saved for a source document. */
    public static String queuedMail(String fsSourceCode, String fsSourceNo) {
        return "SELECT sTransNox"
                + " FROM Send_Mail_Master"
                + " WHERE sSourceCD = " + SQLUtil.toSQL(fsSourceCode)
                + " AND sSourceNo = " + SQLUtil.toSQL(fsSourceNo)
                + " LIMIT 1";
    }
    /**
     * Items of the Brand / Model search (Stock ID, Brand, Model, Variant,
     * Color). The caller adds the filters (record status, industry and
     * category of alias a = Inventory).
     */
    public static String mcItem() {
        return "SELECT"
                + "  a.sStockIDx"
                + ", a.sBarCodex"
                + ", a.sDescript AS xStockDesc"
                + ", a.nUnitPrce"
                + ", a.sIndstCdx"
                + ", a.sCategCd1"
                + ", b.sModelIDx"
                + ", b.sDescript AS xModelNme"
                + ", c.sBrandIDx"
                + ", c.sDescript AS xBrandNme"
                + ", d.sVrntIDxx"
                + ", d.sDescript AS xVrntName"
                + ", e.sColorIDx"
                + ", e.sDescript AS xColorNme"
                + " FROM Inventory a"
                + " LEFT JOIN Model b ON a.sModelIDx = b.sModelIDx"
                + " LEFT JOIN Brand c ON b.sBrandIDx = c.sBrandIDx"
                + " LEFT JOIN Model_Variant d ON a.sVrntIDxx = d.sVrntIDxx"
                + " LEFT JOIN Color e ON a.sColorIDx = e.sColorIDx";
    }
}