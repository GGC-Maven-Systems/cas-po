package ph.com.guanzongroup.cas.po.controller;

import static ph.com.guanzongroup.cas.po.utility.Results.error;
import static ph.com.guanzongroup.cas.po.utility.Results.success;
import java.io.File;
import java.io.FileNotFoundException;
import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import net.sf.jasperreports.engine.JRException;
import net.sf.jasperreports.engine.JRField;
import net.sf.jasperreports.engine.JRParameter;
import net.sf.jasperreports.engine.JasperCompileManager;
import net.sf.jasperreports.engine.JasperExportManager;
import net.sf.jasperreports.engine.JasperFillManager;
import net.sf.jasperreports.engine.JasperPrint;
import net.sf.jasperreports.engine.JasperReport;
import net.sf.jasperreports.engine.data.JRMapCollectionDataSource;
import net.sf.jasperreports.engine.util.JRLoader;
import org.guanzon.appdriver.base.GRiderCAS;
import org.json.simple.JSONObject;
import ph.com.guanzongroup.cas.po.model.Model_PO_Detail;
import ph.com.guanzongroup.cas.po.model.Model_PO_Master;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStaticData;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStatus;

/**
 * Exports the Purchase Order form to a PDF (named after the PO transaction
 * number) without opening the viewer. Used by every industry.
 *
 * <h3>How it works: the report decides what it needs</h3>
 * <p>
 * The exporter opens the report file (.jrxml, or an already compiled .jasper),
 * reads the parameters and fields <b>that the file declares</b>, and fills
 * exactly those. A new layout therefore needs no change in this class: put the
 * file in the reports folder and register it.</p>
 *
 * <p>
 * Each declared parameter / field gets its value from, in this order:</p>
 * <ol>
 * <li>the layout's own hooks ({@link ExtraParameters}, {@link ExtraFields});</li>
 * <li>a registered source ({@link #parameter}, {@link #field}) - the standard
 * ones are listed below;</li>
 * <li>a column of that name: a parameter reads the PO master column, a field
 * reads the PO detail column (e.g. a parameter {@code sReferNox}, or a field
 * {@code nQuantity}, works with no code at all).</li>
 * </ol>
 * <p>
 * The value is then converted to the class the report declares (String, Double,
 * Integer, BigDecimal, java.sql.Date, ...), so a field may be declared as
 * String in one layout and Double in another.</p>
 *
 * <h3>Standard parameters</h3>
 * <p>
 * sBranchNm, sAddressx, sCompany, sCompnyNm (prepared by), sTransNox,
 * dTransDte, sSupplier, sDestination, sDestinationAddresss (also
 * sDestinationAddress), sTerm, sRemarks, sApprval1..sApprval5 (filled only when
 * approved), nQtyTotal, nAmtTotal, nItemTotal.</p>
 *
 * <h3>Standard fields (one row per item)</h3>
 * <p>
 * nRowNo, nQty, sModelCode / sBarCode, sModelName, sColor, nUnitPrice, nDisc,
 * nTotal, sBrand, sModel, sDescription, sLineDescription.</p>
 *
 * <h3>Layouts</h3>
 * <p>
 * Each PDF layout is a {@link Format} registered under a code: its report file,
 * how the item name is written and, optionally, extra parameters / fields. An
 * industry with its own layout calls {@code register(...)} (see
 * {@code createPdfExporter()} in the controller), then passes that code to
 * {@link #export(String)}. A layout can also be tied to the PO's industry and
 * category with {@link #registerFor}; such a rule wins over the format code. A one-off report can be exported with
 * {@link #exportReport(String)} without registering it.</p>
 */
public class PurchaseOrderPdfExporter {

    private static final Logger LOG = Logger.getLogger(PurchaseOrderPdfExporter.class.getName());

    /** Approver slots (sApprval1 ... sApprvalN) the standard sources can fill. */
    private static final int MAX_APPROVERS = 5;

    /** PO_Detail column holding the per-unit discount. CHECK: must match your PO_Detail column. */
    private static final String DISCOUNT_COLUMN = "nDiscount";

    private static final DecimalFormat MONEY = new DecimalFormat("#,##0.00");
    private static final String DATE_PATTERN = "MMM d, yyyy";

    /** Compiled reports, so a batch of emails does not compile the same file again and again. */
    private static final Map<String, CachedReport> REPORTS = new ConcurrentHashMap<>();

    private static final class CachedReport {

        final long modified;
        final JasperReport report;

        CachedReport(long fnModified, JasperReport foReport) {
            modified = fnModified;
            report = foReport;
        }
    }

    // =====================================================================
    // Extension points
    // =====================================================================
    /** Item name printed (sModelName) for one detail row. */
    @FunctionalInterface
    public interface DescriptionBuilder {

        String build(PurchaseOrder foPO, int fnRow) throws Exception;
    }

    /** Extra report parameters of a layout; may also replace a standard one. */
    @FunctionalInterface
    public interface ExtraParameters {

        void add(PurchaseOrder foPO, Map<String, Object> foParams) throws Exception;
    }

    /** Extra fields of a layout for one item row; may also replace a standard one. */
    @FunctionalInterface
    public interface ExtraFields {

        void add(PurchaseOrder foPO, int fnRow, Map<String, Object> foRow) throws Exception;
    }

    /** Source of one report parameter. */
    @FunctionalInterface
    public interface ParameterProvider {

        Object get(Context foContext) throws Exception;
    }

    /** Source of one report field. */
    @FunctionalInterface
    public interface FieldProvider {

        Object get(Line foLine) throws Exception;
    }

    /** One PDF layout. */
    public static final class Format {

        final String report;
        final DescriptionBuilder description;
        final ExtraParameters extra;
        final ExtraFields extraFields;

        Format(String fsReport, DescriptionBuilder foDescription, ExtraParameters foExtra, ExtraFields foExtraFields) {
            report = fsReport;
            description = foDescription;
            extra = foExtra;
            extraFields = foExtraFields;
        }
    }

    /** What a parameter source can read: the PO, its lines and the shared totals. */
    public static final class Context {

        private final PurchaseOrder po;
        private final GRiderCAS grider;
        private final PurchaseOrderAudit audit;
        private final List<Line> lines;
        private List<String> approvers;
        private JSONObject entryBy;

        Context(PurchaseOrder foPO, GRiderCAS foGRider, PurchaseOrderAudit foAudit, List<Line> faLines) {
            po = foPO;
            grider = foGRider;
            audit = foAudit;
            lines = Collections.unmodifiableList(faLines);
        }

        public PurchaseOrder po() {
            return po;
        }

        public Model_PO_Master master() {
            return po.Master();
        }

        public GRiderCAS grider() {
            return grider;
        }

        /** The printed item rows (empty entry rows are already left out). */
        public List<Line> lines() {
            return lines;
        }

        public double qtyTotal() {
            BigDecimal lnTotal = BigDecimal.ZERO;
            for (Line loLine : lines) {
                lnTotal = lnTotal.add(loLine.qty());
            }
            return lnTotal.doubleValue();
        }

        /** Sum of the line totals ((price - discount) x quantity). */
        public double amountTotal() {
            BigDecimal lnTotal = BigDecimal.ZERO;
            for (Line loLine : lines) {
                lnTotal = lnTotal.add(loLine.total());
            }
            return lnTotal.doubleValue();
        }

        /** Approvers of the PO; empty unless the PO is approved. Read once per export. */
        public List<String> approvers() throws Exception {
            if (approvers == null) {
                approvers = PurchaseOrderStatus.APPROVED.equals(po.Master().getTransactionStatus())
                        ? audit.getApprovers(po.Master().getTransactionNo())
                        : new ArrayList<String>();
            }
            return approvers;
        }

        /** Who prepared the PO ("sCompnyNm", "sEntryDte"). Read once per export. */
        public JSONObject entryBy() throws Exception {
            if (entryBy == null) {
                entryBy = audit.getEntryBy(po.Master().getTable(), po.Master().getTransactionNo());
            }
            return entryBy;
        }
    }

    /** One printed item row of the PO. */
    public static final class Line {

        private final PurchaseOrder po;
        private final int index;
        private final int rowNo;
        private final BigDecimal qty;
        private final BigDecimal price;
        private final BigDecimal discount;
        private final DescriptionBuilder description;
        private String name;

        Line(PurchaseOrder foPO, int fnIndex, int fnRowNo, BigDecimal fnQty, BigDecimal fnPrice,
             BigDecimal fnDiscount, DescriptionBuilder foDescription) {
            po = foPO;
            index = fnIndex;
            rowNo = fnRowNo;
            qty = fnQty;
            price = fnPrice;
            discount = fnDiscount;
            description = foDescription;
        }

        public Model_PO_Detail detail() {
            return po.Detail(index);
        }

        /** Position of the line in the PO detail list. */
        public int index() {
            return index;
        }

        /** Printed row number, starting at 1. */
        public int rowNo() {
            return rowNo;
        }

        public BigDecimal qty() {
            return qty;
        }

        public BigDecimal price() {
            return price;
        }

        /** Per-unit discount. */
        public BigDecimal discount() {
            return discount;
        }

        /** (unit price - discount) x quantity. */
        public BigDecimal total() {
            return price.subtract(discount).multiply(qty);
        }

        /** The layout's item name + the description typed on the PO line. Built once, when first asked. */
        public String name() throws Exception {
            if (name == null) {
                String lsName = description.build(po, index);
                String lsLineDescription = text(detail().getDescription()).trim();
                if (!lsLineDescription.isEmpty() && !lsLineDescription.equalsIgnoreCase(lsName.trim())) {
                    lsName = PurchaseOrderPrinter.join(lsName, lsLineDescription);
                }
                name = lsName;
            }
            return name;
        }
    }

    // =====================================================================
    // State
    // =====================================================================
    private final PurchaseOrder poPO;
    private final GRiderCAS poGRider;
    private final PurchaseOrderAudit poAudit;
    private final Map<String, Format> poFormats = new LinkedHashMap<>();
    /** Layouts chosen by the PO's industry and category (key: industry|category, "*" = any). */
    private final Map<String, Format> poRules = new LinkedHashMap<>();
    private final Map<String, ParameterProvider> poParameters = new LinkedHashMap<>();
    private final Map<String, FieldProvider> poFields = new LinkedHashMap<>();

    private final DescriptionBuilder poPlain = (loPO, lnRow) -> text(loPO.Detail(lnRow).Inventory().getDescription());

    public PurchaseOrderPdfExporter(PurchaseOrder foPO, GRiderCAS foGRider, PurchaseOrderAudit foAudit) {
        poPO = foPO;
        poGRider = foGRider;
        poAudit = foAudit;

        registerStandardParameters();
        registerStandardFields();

        //the layouts the printer already has
        DescriptionBuilder loBrandModel = (loPO, lnRow) -> {
            Model_PO_Detail loDetail = loPO.Detail(lnRow);
            return PurchaseOrderPrinter.join(
                    PurchaseOrderPrinter.join(text(loDetail.Inventory().Brand().getDescription()),
                            text(loDetail.Inventory().Model().getDescription())),
                    text(loDetail.Inventory().getDescription()));
        };
        register(PurchaseOrderStaticData.Printing_CAR_MC_MPUnit_Appliance,
                "PurchaseOrderMPToEmail.jrxml", poPlain);
        register(PurchaseOrderStaticData.Printing_CARSp_MCSp_General,
                "PurchaseOrderMPToEmail.jrxml", loBrandModel);
        register(PurchaseOrderStaticData.Printing_Pedritos,
                "PurchaseOrderMPToEmail.jrxml", loBrandModel);
    }

    // =====================================================================
    // Layouts
    // =====================================================================
    /**
     * Adds (or replaces) a layout. {@code fsReport} is a .jrxml (compiled when
     * needed) or a compiled .jasper file name in the config reports folder, or an
     * absolute path.
     */
    public PurchaseOrderPdfExporter register(String fsCode, String fsReport) {
        return register(fsCode, fsReport, poPlain, null, null);
    }

    public PurchaseOrderPdfExporter register(String fsCode, String fsReport, DescriptionBuilder foDescription) {
        return register(fsCode, fsReport, foDescription, null, null);
    }

    public PurchaseOrderPdfExporter register(String fsCode, String fsReport,
                                             DescriptionBuilder foDescription, ExtraParameters foExtra) {
        return register(fsCode, fsReport, foDescription, foExtra, null);
    }

    public PurchaseOrderPdfExporter register(String fsCode, String fsReport,
                                             DescriptionBuilder foDescription, ExtraParameters foExtra, ExtraFields foExtraFields) {
        poFormats.put(fsCode, new Format(fsReport, foDescription != null ? foDescription : poPlain, foExtra, foExtraFields));
        return this;
    }

    public boolean hasFormat(String fsCode) {
        return poFormats.containsKey(fsCode);
    }

    // =====================================================================
    // Layout chosen by the PO's industry and category
    // =====================================================================
    /**
     * Uses this report for POs of the given industry and category. Pass null
     * (or "*") for "any": {@code registerFor("0001", null, ...)} is every
     * category of industry 0001. The most specific rule wins:
     * industry + category, then industry only, then category only. When no
     * rule fits, the format code given to {@link #export(String)} is used.
     */
    public PurchaseOrderPdfExporter registerFor(String fsIndustry, String fsCategory, String fsReport) {
        return registerFor(fsIndustry, fsCategory, fsReport, poPlain, null, null);
    }

    public PurchaseOrderPdfExporter registerFor(String fsIndustry, String fsCategory, String fsReport,
                                                DescriptionBuilder foDescription) {
        return registerFor(fsIndustry, fsCategory, fsReport, foDescription, null, null);
    }

    public PurchaseOrderPdfExporter registerFor(String fsIndustry, String fsCategory, String fsReport,
                                                DescriptionBuilder foDescription, ExtraParameters foExtra, ExtraFields foExtraFields) {
        poRules.put(ruleKey(fsIndustry, fsCategory),
                new Format(fsReport, foDescription != null ? foDescription : poPlain, foExtra, foExtraFields));
        return this;
    }

    private static String ruleKey(String fsIndustry, String fsCategory) {
        return anyIfBlank(fsIndustry) + "|" + anyIfBlank(fsCategory);
    }

    private static String anyIfBlank(String fsValue) {
        return fsValue == null || fsValue.trim().isEmpty() ? "*" : fsValue.trim();
    }

    /**
     * The layout for the loaded PO: a matching industry/category rule, else the
     * registered format code; null when neither exists.
     */
    private Format choose(String fsFallbackCode) {
        String lsIndustry = anyIfBlank(poPO.Master().getIndustryID());
        String lsCategory = anyIfBlank(poPO.Master().getCategoryCode());

        Format loFormat = poRules.get(lsIndustry + "|" + lsCategory);
        if (loFormat == null) {
            loFormat = poRules.get(lsIndustry + "|*");
        }
        if (loFormat == null) {
            loFormat = poRules.get("*|" + lsCategory);
        }
        if (loFormat == null && fsFallbackCode != null) {
            loFormat = poFormats.get(fsFallbackCode);
        }
        return loFormat;
    }

    // =====================================================================
    // Value sources (shared by every layout)
    // =====================================================================
    /** Adds (or replaces) the source of a report parameter, for every layout. */
    public PurchaseOrderPdfExporter parameter(String fsName, ParameterProvider foProvider) {
        poParameters.put(fsName, foProvider);
        return this;
    }

    /** Adds (or replaces) the source of a report field, for every layout. */
    public PurchaseOrderPdfExporter field(String fsName, FieldProvider foProvider) {
        poFields.put(fsName, foProvider);
        return this;
    }

    private void registerStandardParameters() {
        parameter("sBranchNm", c -> c.grider().getBranchName());
        parameter("sCompany", c -> c.master().Company().getCompanyName());
        parameter("sAddressx", c -> PurchaseOrderPrinter.address(
                c.master().Company().getCompanyAddress(),
                c.master().Company().TownCity().getDescription(),
                c.master().Company().TownCity().Province().getDescription()));
        parameter("sSupplier", c -> c.master().Supplier().getCompanyName());
        parameter("sDestination", c -> c.master().Branch().getBranchName());

        ParameterProvider loDestinationAddress = c -> PurchaseOrderPrinter.address(
                c.master().Branch().getAddress(),
                c.master().Branch().TownCity().getDescription(),
                c.master().Branch().TownCity().Province().getDescription());
        //the current layouts spell it with three s's; the correct spelling works too
        parameter("sDestinationAddresss", loDestinationAddress);
        parameter("sDestinationAddress", loDestinationAddress);

        parameter("sTransNox", c -> c.master().getTransactionNo());
        parameter("dTransDte", c -> c.master().getTransactionDate());
        parameter("sRemarks", c -> c.master().getRemarks());
        parameter("sTerm", c -> c.master().Term() != null ? c.master().Term().getDescription() : "");

        //prepared by
        parameter("sCompnyNm", c -> {
            JSONObject loEntry = c.entryBy();
            return text(loEntry.get("sCompnyNm")).isEmpty()
                    ? ""
                    : "Prepared by: " + loEntry.get("sCompnyNm") + " " + text(loEntry.get("sEntryDte"));
        });

        //approvers (filled only when approved)
        for (int lnCtr = 1; lnCtr <= MAX_APPROVERS; lnCtr++) {
            final int lnSlot = lnCtr - 1;
            parameter("sApprval" + lnCtr, c -> {
                List<String> laApprovers = c.approvers();
                return lnSlot < laApprovers.size() ? laApprovers.get(lnSlot) : "";
            });
        }

        //totals
        parameter("nQtyTotal", Context::qtyTotal);
        parameter("nAmtTotal", Context::amountTotal);
        parameter("nItemTotal", c -> c.lines().size());
    }

    private void registerStandardFields() {
        field("nRowNo", Line::rowNo);
        field("nQty", Line::qty);
        //CHECK: sModelCode is the item barcode; use the model's own code if the layout means that
        field("sModelCode", l -> text(l.detail().Inventory().getBarCode()));
        field("sBarCode", l -> text(l.detail().Inventory().getBarCode()));
        field("sModelName", Line::name);
        field("sColor", l -> text(l.detail().Inventory().Color().getDescription()));
        field("nUnitPrice", Line::price);
        field("nDisc", Line::discount);
        field("nTotal", Line::total);
        field("sBrand", l -> text(l.detail().Inventory().Brand().getDescription()));
        field("sModel", l -> text(l.detail().Inventory().Model().getDescription()));
        field("sDescription", l -> text(l.detail().Inventory().getDescription()));
        field("sLineDescription", l -> text(l.detail().getDescription()));
    }

    // =====================================================================
    // Export
    // =====================================================================
    /**
     * Exports the loaded PO in the layout to configPath/temp/{PO no}.pdf.
     * The result carries "fileName" (for Send_Mail_Master.sAttached) and
     * "path". An existing file of the same PO is replaced.
     */
    public JSONObject export(String fsFormatCode) {
        return export(fsFormatCode, null);
    }

    /** Exports with the layout chosen by the PO's industry and category only (no fallback code). */
    public JSONObject export() {
        return export((String) null, null);
    }

    /** Same as {@link #export(String)} with a file name of your own (".pdf" is added when missing). */
    public JSONObject export(String fsFormatCode, String fsFileName) {
        Format loFormat = choose(fsFormatCode);
        if (loFormat == null) {
            return error("No PDF layout for this industry/category and unknown PDF format: " + fsFormatCode);
        }
        return exportWith(loFormat, fsFileName);
    }

    /**
     * Exports the loaded PO with any report file (.jrxml / .jasper) without
     * registering it first; the item name is the plain item description.
     */
    public JSONObject exportReport(String fsReport) {
        return exportWith(new Format(fsReport, poPlain, null, null), null);
    }

    private JSONObject exportWith(Format foFormat, String fsFileName) {
        try {
            JasperPrint loPrint = fill(foFormat);

            String lsFileName = fsFileName == null || fsFileName.trim().isEmpty()
                    ? poPO.Master().getTransactionNo() + ".pdf"
                    : fsFileName.trim();
            if (!lsFileName.toLowerCase().endsWith(".pdf")) {
                lsFileName += ".pdf";
            }

            File loFolder = new File(configPath() + "/temp");
            if (!loFolder.exists() && !loFolder.mkdirs()) {
                return error("Unable to create the folder " + loFolder.getPath());
            }

            File loFile = new File(loFolder, lsFileName);
            JasperExportManager.exportReportToPdfFile(loPrint, loFile.getPath());
            if (!loFile.exists() || loFile.length() == 0) {
                return error("The purchase order PDF was not created.");
            }

            JSONObject loJSON = success();
            loJSON.put("fileName", lsFileName);
            loJSON.put("path", loFile.getPath());
            return loJSON;
        } catch (FileNotFoundException ex) {
            LOG.log(Level.SEVERE, "Purchase order PDF export failed", ex);
            return error(ex.getMessage());
        } catch (Exception ex) {
            LOG.log(Level.SEVERE, "Purchase order PDF export failed", ex);
            return error("Unable to export the purchase order to PDF.");
        }
    }

    /** Fills the layout with the loaded PO; null when the code is not registered. */
    public JasperPrint build(String fsFormatCode) throws Exception {
        Format loFormat = choose(fsFormatCode);
        return loFormat == null ? null : fill(loFormat);
    }

    private JasperPrint fill(Format foFormat) throws Exception {
        JasperReport loReport = load(reportPath(foFormat.report));

        Context loContext = new Context(poPO, poGRider, poAudit, buildLines(foFormat));
        Map<String, Object> laParams = buildParameters(loReport, loContext, foFormat);
        List<Map<String, ?>> laRows = buildRows(loReport, loContext, foFormat);

        return JasperFillManager.fillReport(loReport, laParams, new JRMapCollectionDataSource(laRows));
    }

    // =====================================================================
    // Report parameters (the ones the report file declares)
    // =====================================================================
    private Map<String, Object> buildParameters(JasperReport foReport, Context foContext, Format foFormat) throws Exception {
        Map<String, Object> laParams = new HashMap<>();

        for (JRParameter loParam : foReport.getParameters()) {
            if (loParam.isSystemDefined()) {
                continue;
            }
            laParams.put(loParam.getName(), resolveParameter(loParam.getName(), foContext));
        }

        //the layout's own parameters, or its replacements of a standard one
        if (foFormat.extra != null) {
            foFormat.extra.add(poPO, laParams);
        }

        //convert to the class the report declares
        for (JRParameter loParam : foReport.getParameters()) {
            if (!loParam.isSystemDefined() && laParams.containsKey(loParam.getName())) {
                laParams.put(loParam.getName(), coerce(laParams.get(loParam.getName()), loParam.getValueClass()));
            }
        }
        return laParams;
    }

    private Object resolveParameter(String fsName, Context foContext) throws Exception {
        ParameterProvider loProvider = poParameters.get(fsName);
        if (loProvider != null) {
            return loProvider.get(foContext);
        }

        //no source: a PO master column of that name
        try {
            return foContext.master().getValue(fsName);
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Report parameter {0} has no value source; left blank.", fsName);
            return null;
        }
    }

    // =====================================================================
    // Item rows (the fields the report file declares)
    // =====================================================================
    /** The printed lines; those without an item (the empty entry row) are skipped. */
    private List<Line> buildLines(Format foFormat) throws Exception {
        List<Line> laLines = new ArrayList<>();
        int lnRowNo = 0;

        for (int lnCtr = 0; lnCtr < poPO.getDetailCount(); lnCtr++) {
            Model_PO_Detail loDetail = poPO.Detail(lnCtr);
            if (text(loDetail.getStockID()).trim().isEmpty()) {
                continue;
            }

            BigDecimal lnPrice = loDetail.getUnitPrice() != null
                    ? new BigDecimal(loDetail.getUnitPrice().toString()) : BigDecimal.ZERO;
            BigDecimal lnQty = loDetail.getQuantity() != null
                    ? new BigDecimal(loDetail.getQuantity().toString()) : BigDecimal.ZERO;

            laLines.add(new Line(poPO, lnCtr, ++lnRowNo, lnQty, lnPrice, discount(loDetail), foFormat.description));
        }
        return laLines;
    }

    /**
     * One map per item, keyed by the field names the report declares. A map is
     * used instead of a bean so any layout's names match exactly.
     */
    private List<Map<String, ?>> buildRows(JasperReport foReport, Context foContext, Format foFormat) throws Exception {
        List<Map<String, ?>> laRows = new ArrayList<>();
        JRField[] laFields = foReport.getFields();

        for (Line loLine : foContext.lines()) {
            Map<String, Object> laRow = new HashMap<>();

            for (JRField loField : laFields) {
                laRow.put(loField.getName(), resolveField(loField.getName(), loLine));
            }

            //the layout's own fields, or its replacements of a standard one
            if (foFormat.extraFields != null) {
                foFormat.extraFields.add(poPO, loLine.index(), laRow);
            }

            for (JRField loField : laFields) {
                if (laRow.containsKey(loField.getName())) {
                    laRow.put(loField.getName(), coerce(laRow.get(loField.getName()), loField.getValueClass()));
                }
            }
            laRows.add(laRow);
        }
        return laRows;
    }

    private Object resolveField(String fsName, Line foLine) throws Exception {
        FieldProvider loProvider = poFields.get(fsName);
        if (loProvider != null) {
            return loProvider.get(foLine);
        }

        //no source: a PO detail column of that name
        try {
            return foLine.detail().getValue(fsName);
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Report field {0} has no value source; left blank.", fsName);
            return null;
        }
    }

    /** Per-unit discount of a line; 0 when empty or the column is not available. */
    private static BigDecimal discount(Model_PO_Detail foDetail) {
        try {
            Object loValue = foDetail.getValue(DISCOUNT_COLUMN);
            return loValue instanceof Number ? new BigDecimal(loValue.toString()) : BigDecimal.ZERO;
        } catch (Exception ex) {
            LOG.log(Level.WARNING, "Discount column " + DISCOUNT_COLUMN + " is not available", ex);
            return BigDecimal.ZERO;
        }
    }

    // =====================================================================
    // Report file
    // =====================================================================
    private static String reportPath(String fsReport) {
        return new File(fsReport).isAbsolute() ? fsReport : configPath() + "/reports/" + fsReport;
    }

    /** Opens a .jasper, or compiles a .jrxml; kept until the file changes. */
    private static JasperReport load(String fsPath) throws JRException, FileNotFoundException {
        File loFile = new File(fsPath);
        if (!loFile.isFile()) {
            throw new FileNotFoundException("The report file was not found: " + fsPath);
        }

        CachedReport loCached = REPORTS.get(fsPath);
        if (loCached != null && loCached.modified == loFile.lastModified()) {
            return loCached.report;
        }

        JasperReport loReport = fsPath.toLowerCase().endsWith(".jasper")
                ? (JasperReport) JRLoader.loadObject(loFile)
                : JasperCompileManager.compileReport(fsPath);
        REPORTS.put(fsPath, new CachedReport(loFile.lastModified(), loReport));
        return loReport;
    }

    // =====================================================================
    // Value conversion to the class the report declares
    // =====================================================================
    private static Object coerce(Object foValue, Class<?> foTarget) {
        if (foTarget == null) {
            return foValue;
        }
        if (foValue == null) {
            return String.class.equals(foTarget) ? "" : null;
        }
        if (foTarget.isInstance(foValue)) {
            return foValue;
        }

        if (String.class.equals(foTarget)) {
            if (foValue instanceof BigDecimal || foValue instanceof Double || foValue instanceof Float) {
                return MONEY.format(foValue);
            }
            if (foValue instanceof java.util.Date) {
                return new SimpleDateFormat(DATE_PATTERN).format((java.util.Date) foValue);
            }
            return foValue.toString();
        }

        if (Number.class.isAssignableFrom(foTarget)) {
            BigDecimal lnValue = toBigDecimal(foValue);
            if (lnValue == null) {
                return null;
            }
            if (Double.class.equals(foTarget)) {
                return lnValue.doubleValue();
            } else if (Integer.class.equals(foTarget)) {
                return lnValue.intValue();
            } else if (Long.class.equals(foTarget)) {
                return lnValue.longValue();
            } else if (Float.class.equals(foTarget)) {
                return lnValue.floatValue();
            } else if (Short.class.equals(foTarget)) {
                return lnValue.shortValue();
            } else if (java.math.BigInteger.class.equals(foTarget)) {
                return lnValue.toBigInteger();
            }
            return foValue;
        }

        if (foValue instanceof java.util.Date) {
            long lnTime = ((java.util.Date) foValue).getTime();
            if (java.sql.Date.class.equals(foTarget)) {
                return new java.sql.Date(lnTime);
            } else if (java.sql.Timestamp.class.equals(foTarget)) {
                return new java.sql.Timestamp(lnTime);
            } else if (java.sql.Time.class.equals(foTarget)) {
                return new java.sql.Time(lnTime);
            }
        }

        if (Boolean.class.equals(foTarget)) {
            String lsValue = foValue.toString().trim();
            return "1".equals(lsValue) || "true".equalsIgnoreCase(lsValue) || "Y".equalsIgnoreCase(lsValue);
        }

        return foValue; //not a known conversion: let the report report it
    }

    private static BigDecimal toBigDecimal(Object foValue) {
        try {
            String lsValue = foValue.toString().replace(",", "").trim();
            return lsValue.isEmpty() ? null : new BigDecimal(lsValue);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private static String configPath() {
        return System.getProperty("sys.default.path.temp");
    }

    private static String text(Object foValue) {
        return foValue == null ? "" : foValue.toString();
    }
}