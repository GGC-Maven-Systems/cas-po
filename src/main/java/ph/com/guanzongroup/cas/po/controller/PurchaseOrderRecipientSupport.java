package ph.com.guanzongroup.cas.po.controller;

import java.sql.SQLException;
import java.util.List;
import org.guanzon.appdriver.base.GuanzonException;
import org.guanzon.cas.parameter.model.Model_Supplier_Email;
import org.json.simple.JSONObject;
import ph.com.guanzongroup.cas.po.model.Model_PO_Master;

/**
 * What the recipient screens need from a purchase order, whatever the industry.
 * Implemented by PurchaseOrderMP, PurchaseOrderMC and any other industry PO.
 * Keep this in the same package as the PO classes.
 */
public interface PurchaseOrderRecipientSupport {

    /** Already public in PurchaseOrder; declared so the controllers can read the header. */
    Model_PO_Master Master();

    /** Already public in PurchaseOrder (EditMode.READY, ADDNEW, UPDATE, ...). */
    int getEditMode();

    List<Model_Supplier_Email> getSupplierEmails() throws SQLException, GuanzonException;

    boolean canMaintainSupplierEmails();

    JSONObject addSupplierEmail(String fsEmail, String fsContactPerson, String fsRecipientType)
            throws SQLException, GuanzonException, CloneNotSupportedException;

    JSONObject setSupplierEmailStatus(String fsEmail, boolean fbActive)
            throws SQLException, GuanzonException;
}
