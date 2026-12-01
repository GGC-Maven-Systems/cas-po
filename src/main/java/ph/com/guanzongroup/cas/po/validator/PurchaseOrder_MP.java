package ph.com.guanzongroup.cas.po.validator;

import java.sql.SQLException;
import org.guanzon.appdriver.base.GuanzonException;
import org.json.simple.JSONObject;
import ph.com.guanzongroup.cas.po.model.Model_PO_Detail;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStatus;

/**
 * Purchase Order validator for the Mobile Phone industry.
 *
 * The shared General Inventory rules always run first (see
 * {@link PurchaseOrderValidator}). Put Mobile Phone-only rules in the hooks below.
 * Delete the hooks you don't need; the base class already returns success.
 */
public class PurchaseOrder_MP extends PurchaseOrderValidator {

    // ------------------------------------------------------------------
    // Settings: tune a shared rule for Mobile Phone (remove if not needed)
    // ------------------------------------------------------------------
    // @Override
    // protected double getPriceTolerancePct() {
    //     return 0.0000; //e.g. allow a small price difference vs quotation
    // }

    // ------------------------------------------------------------------
    // Source lines
    // ------------------------------------------------------------------
    /**
     * Same checks as the shared rule, but against the requested quantity
     * (nQuantity): Mobile Phone has no stock request approval.
     */
    @Override
    protected JSONObject validateStockRequestLine(Model_PO_Detail foDetail)
            throws SQLException, GuanzonException, CloneNotSupportedException {
        Object loQuantity = foDetail.InvStockRequestDetail().getValue("nQuantity");
        double lnRequested = loQuantity instanceof Number ? ((Number) loQuantity).doubleValue() : 0.00;

        //remaining = nQuantity - (nCancelld + nIssueQty + quantity ordered by OTHER POs)
        if (PurchaseOrderStatus.CONFIRMED.equals(psTranStat)
                || PurchaseOrderStatus.APPROVED.equals(psTranStat)) {
            double lnRemaining = lnRequested
                    - (foDetail.InvStockRequestDetail().getCancelled()
                    + foDetail.InvStockRequestDetail().getIssued()
                    + getOrderedByOtherPOs(foDetail));
            if (lnRemaining <= 0.00) {
                return error("Discrepancy: Stock requests related to this order number have already been processed.");
            }
        }

        if (num(foDetail.getQuantity()) > lnRequested) {
            return error("Discrepancy: Order Quantity cannot greater than request quantity, please enter valid order quantity.");
        }

        if (PurchaseOrderStatus.RETURNED.equals(poMaster.getTransactionStatus()) && lnRequested == 0) {
            return error("All stock requests related to this order number have already been processed.");
        }

        return success();
    }

    // ------------------------------------------------------------------
    // Mobile Phone rules per status
    // ------------------------------------------------------------------
    @Override
    protected JSONObject industryNewRules() throws SQLException, GuanzonException {
        //TODO Mobile Phone rules for saving an OPEN purchase order
        //Example (needs setDetail() from the controller):
        //for (Model_PO_Detail loDetail : getDetails()) {
        //    if (...) return error("...");
        //}
        return success();
    }

    @Override
    protected JSONObject industryConfirmedRules() throws SQLException, GuanzonException {
        //TODO Mobile Phone rules before confirmation
        return success();
    }

    @Override
    protected JSONObject industryApprovedRules() throws SQLException, GuanzonException {
        //TODO Mobile Phone rules before approval (run before the authorization matrix)
        return success();
    }

    @Override
    protected JSONObject industryCancelledRules() throws SQLException, GuanzonException {
        //TODO Mobile Phone rules before cancellation
        return success();
    }

    @Override
    protected JSONObject industryVoidRules() throws SQLException, GuanzonException {
        //TODO Mobile Phone rules before voiding
        return success();
    }
}