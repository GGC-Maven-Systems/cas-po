package ph.com.guanzongroup.cas.po.controller;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.junit.Assume.assumeTrue;
import java.io.File;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.guanzon.appdriver.agent.MatrixAuthChecker;
import org.guanzon.appdriver.base.GRiderCAS;
import org.guanzon.appdriver.base.GuanzonException;
import org.guanzon.appdriver.base.MiscUtil;
import org.guanzon.appdriver.base.SQLUtil;
import org.guanzon.appdriver.constant.RecordStatus;
import org.guanzon.cas.parameter.model.Model_Supplier_Email;
import org.json.simple.JSONObject;
import org.junit.Before;
import org.junit.Test;
import ph.com.guanzongroup.cas.po.status.POStatus;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStaticData;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStatus;
import ph.com.guanzongroup.cas.po.utility.Results;
import org.json.simple.parser.ParseException;

/**
 * Approves one purchase order and checks that its email was queued and sent.
 *
 * <p>
 * This is NOT a dry run: it changes the PO, posts the inventory ledger and
 * sends a real email. Use a TEST database. It is skipped while TRANSACTION_NO
 * is empty. The email goes to the supplier's active addresses in
 * Supplier_Email.</p>
 *
 * <p>
 * TEST ONLY: the controller used here skips the authority matrix
 * (authorizeStatus is overridden), so the approval completes instead of
 * stopping at the pending status ('E'). The validator still runs. Never copy
 * that override into PurchaseOrderMP / PurchaseOrder.</p>
 *
 * <p>
 * Expected flow: Open -> Confirm (auto-approve) or Confirmed / Approve-pending
 * -> Approve -> status "5" -> PDF exported -> Send_Mail_Master inserted
 * (cStatusxx = 0) -> email sent -> cStatusxx = 2.</p>
 */
public class PurchaseOrderApproveEmailTest {

    /** An Open, Confirmed or Approve-pending ('E') MP purchase order in the test database. */
    private static final String TRANSACTION_NO = "C0A926000015";

    /** Must match sys.default.path.temp: the PDF is written to {this}/temp/{PO no}.pdf. */
    private static final String TEMP_PATH = "D:/temp";

    /** CHECK: the same paths your application (PurchaseOrderMPApp) sets at startup. */
    @Before
    public void setPaths() {
        System.setProperty("sys.default.path.config", "D:/GGC_Maven_Systems");
        System.setProperty("sys.default.path.metadata", "D:/GGC_Maven_Systems/config/metadata/new/");
        System.setProperty("sys.default.path.temp", TEMP_PATH);
        System.setProperty("sys.default.path.temp.attachments", "D:/GGC_Maven_Systems/temp/attachments");
        //CHECK: PurchaseOrderMPApp uses D:/GGC_Maven_Systems/access.token (without /config)
        System.setProperty("sys.default.client.token", "D:/GGC_Maven_Systems/client.token");
        System.setProperty("sys.default.access.token", "D:/GGC_Maven_Systems/config/access.token");
    }

    @Test
    public void approveSendsEmail() throws Exception {
        assumeTrue("Set TRANSACTION_NO to run this test.", !TRANSACTION_NO.isEmpty());

        GRiderCAS loDriver = MiscUtil.Connect();
        assertTrue("Unable to connect to the database.", loDriver != null);

        PurchaseOrderMP loPO = new PurchaseOrderMP() {
            //TEST ONLY: skip the authority matrix so the approval completes
            @Override
            protected JSONObject authorizeStatus(String fsStatus, String fsPendingRemarks,
                                                 String fsEvent, MatrixAuthChecker[] foCheck)
                    throws ParseException, SQLException, GuanzonException, CloneNotSupportedException {
                foCheck[0] = null;                          //no matrix: postAuth() is skipped
                JSONObject loJSON = isEntryOkay(fsStatus);  //keep the validator
                return Results.isSuccess(loJSON) ? Results.success() : loJSON;
            }
        };
        loPO.setApplicationDriver(loDriver);
        loPO.setBranchCode(loDriver.getBranchCode());

        System.out.println("User: " + loDriver.getUserID() + ", level: " + loDriver.getUserLevel());

        check("Init", loPO.InitTransaction());
        check("Open", loPO.OpenTransaction(TRANSACTION_NO));
        checkRecipients(loPO);

        String lsStatus = loPO.Master().getTransactionStatus();
        System.out.println("Status before: " + lsStatus + " (" + POStatus.label(lsStatus) + ")");

        JSONObject loResult;
        if (PurchaseOrderStatus.OPEN.equals(lsStatus)) {
            //confirms, then auto-approves
            loResult = loPO.ConfirmTransaction("Email test");
        } else if (PurchaseOrderStatus.CONFIRMED.equals(lsStatus)
                || (POStatus.isPending(lsStatus) && POStatus.of(lsStatus) == POStatus.APPROVED)) {
            //Confirmed, or Approve-pending (E): approve it
            //the validator counts only loaded attachments
            System.out.println("Attachments: " + loPO.loadAttachments());
            loResult = loPO.ApproveTransaction("Email test");
        } else {
            fail("The PO must be Open, Confirmed or Approve-pending (E). Current status: " + lsStatus
                    + " (" + POStatus.label(lsStatus) + ")");
            return;
        }
        check("Approve", loResult);

        String lsAfter = loPO.Master().getTransactionStatus();
        System.out.println("Status after: " + lsAfter + " (" + POStatus.label(lsAfter) + ")");
        if (POStatus.isPending(lsAfter)) {
            fail("Approval is still pending (status " + lsAfter + "), so no email was queued. "
                    + loResult.get("message"));
        }
        assertEquals("PO status", PurchaseOrderStatus.APPROVED, lsAfter);

        //the PDF is exported to {sys.default.path.temp}/temp/{PO no}.pdf
        File loPdf = new File(TEMP_PATH + "/temp", TRANSACTION_NO + ".pdf");
        assertTrue("PDF not found: " + loPdf.getPath(), loPdf.isFile() && loPdf.length() > 0);
        System.out.println("PDF: " + loPdf.getPath() + " (" + loPdf.length() + " bytes)");

        //approval is "success" even when sending fails, so check the email record itself
        assertEquals("Email not sent (cStatusxx). " + loResult.get("message"),
                "2", mailStatus(loDriver, loPO));
        System.out.println("Sent. Check the inboxes listed above.");
    }

    private static void check(String fsStep, JSONObject foResult) {
        System.out.println(fsStep + ": " + foResult.toJSONString());
        assertTrue(fsStep + " failed: " + foResult.get("message"), Results.isSuccess(foResult));
    }

    /** Prints who will receive the email (from Supplier_Email); needs at least one "To". */
    private static void checkRecipients(PurchaseOrderMP foPO) throws Exception {
        int lnTo = 0;
        for (Model_Supplier_Email loEmail : foPO.getSupplierEmails()) {
            if (!RecordStatus.ACTIVE.equals(loEmail.getRecordStatus())) {
                continue;
            }
            String lsType = loEmail.getRecipientType();
            if (PurchaseOrderStaticData.RECIPIENT_CODE_TO.equals(lsType)) {
                System.out.println("To : " + loEmail.getEmailAddress());
                lnTo++;
            } else if (PurchaseOrderStaticData.RECIPIENT_CODE_CC.equals(lsType)) {
                System.out.println("CC : " + loEmail.getEmailAddress());
            } else if (PurchaseOrderStaticData.RECIPIENT_CODE_BCC.equals(lsType)) {
                System.out.println("BCC: " + loEmail.getEmailAddress());
            }
        }
        assertTrue("The supplier has no active \"To\" (0) email address.", lnTo > 0);
    }

    private static String mailStatus(GRiderCAS foDriver, PurchaseOrderMP foPO) throws Exception {
        ResultSet loRS = foDriver.executeQuery(
                PurchaseOrderQueries.queuedMail(foPO.getSourceCode(), TRANSACTION_NO));
        String lsMailNo;
        try {
            assertTrue("No Send_Mail_Master record was inserted.", loRS != null && loRS.next());
            lsMailNo = loRS.getString("sTransNox");
        } finally {
            MiscUtil.close(loRS);
        }

        loRS = foDriver.executeQuery(
                "SELECT cStatusxx FROM Send_Mail_Master WHERE sTransNox = " + SQLUtil.toSQL(lsMailNo));
        try {
            assertTrue("Email record " + lsMailNo + " not found.", loRS.next());
            return loRS.getString("cStatusxx");
        } finally {
            MiscUtil.close(loRS);
        }
    }

    /** Prints the PO's current status and every Send_Mail_Master row of it. */
    @Test
    public void showMailRecords() throws Exception {
        GRiderCAS loDriver = MiscUtil.Connect();
        assertTrue("Unable to connect to the database.", loDriver != null);

        System.out.println("Lookup SQL: " + PurchaseOrderQueries.queuedMail(
                org.guanzon.cas.inv.InvTransCons.PURCHASE_ORDER, TRANSACTION_NO));

        ResultSet loPoRS = loDriver.executeQuery(
                "SELECT cTranStat FROM PO_Master WHERE sTransNox = " + SQLUtil.toSQL(TRANSACTION_NO));
        if (loPoRS != null && loPoRS.next()) {
            String lsStat = loPoRS.getString("cTranStat");
            System.out.println("PO status: " + lsStat + " (" + POStatus.label(lsStat) + ")");
        }
        MiscUtil.close(loPoRS);

        ResultSet loRS = loDriver.executeQuery(
                "SELECT * FROM Send_Mail_Master WHERE sSourceNo = " + SQLUtil.toSQL(TRANSACTION_NO));
        int lnRows = 0;
        while (loRS.next()) {
            lnRows++;
            for (int lnCol = 1; lnCol <= loRS.getMetaData().getColumnCount(); lnCol++) {
                System.out.println(loRS.getMetaData().getColumnName(lnCol) + " = " + loRS.getString(lnCol));
            }
        }
        System.out.println("Rows found: " + lnRows);
        MiscUtil.close(loRS);
    }
}