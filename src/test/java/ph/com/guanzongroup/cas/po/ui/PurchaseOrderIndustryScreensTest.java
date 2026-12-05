package ph.com.guanzongroup.cas.po.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import ph.com.guanzongroup.appdriver.agent.screen.ScreenEntry;
import org.junit.Test;
import ph.com.guanzongroup.cas.po.status.PurchaseOrderStaticData;

/**
 * The industries' PO screens (integsys PurchaseOrder_EntryMC, ...): every
 * integsys menu object opens a screen with the right profile.
 */
public class PurchaseOrderIndustryScreensTest {

    private static final String INTEGSYS = "ph.com.guanzongroup.integsys.views.PurchaseOrder_";
    private static final String[] STEPS = {"Entry", "Confirmation", "Approval", "History"};

    private static Map<String, ScreenEntry> byKey() {
        Map<String, ScreenEntry> laKeys = new HashMap<>();
        for (ScreenEntry entry : new PurchaseOrderScreens().getScreens()) {
            for (String lsKey : entry.getKeys()) {
                assertTrue("key twice: " + lsKey, laKeys.put(lsKey, entry) == null);
            }
        }
        return laKeys;
    }

    private static PurchaseOrderProfile profileOf(ScreenEntry foEntry) throws Exception {
        Object loScreen = foEntry.getControllerClass().getDeclaredConstructor().newInstance();
        for (Class<?> c = loScreen.getClass(); c != Object.class; c = c.getSuperclass()) {
            try {
                Field loField = c.getDeclaredField("poProfile");
                loField.setAccessible(true);
                return (PurchaseOrderProfile) loField.get(loScreen);
            } catch (NoSuchFieldException ignored) {
                //look in the parent
            }
        }
        throw new AssertionError("no profile in " + foEntry);
    }

    @Test
    public void everyIndustryMenuObjectOpensItsProfile() throws Exception {
        Map<String, ScreenEntry> laKeys = byKey();
        Object[][] laExpected = {
            {"", PurchaseOrderProfile.GENERAL},
            {"SPCar", PurchaseOrderProfile.SPARE_PARTS}, {"SPMC", PurchaseOrderProfile.SPARE_PARTS},
            {"MonarchHospitality", PurchaseOrderProfile.SPARE_PARTS},
            {"MC", PurchaseOrderProfile.UNITS}, {"Car", PurchaseOrderProfile.UNITS_PRE_OWNED},
            {"MP", PurchaseOrderProfile.UNITS_BARCODE}, {"Appliances", PurchaseOrderProfile.UNITS_BARCODE},
            {"LP", PurchaseOrderProfile.FOOD}, {"MonarchFood", PurchaseOrderProfile.FOOD}};
        for (String lsStep : STEPS) {
            for (Object[] laRow : laExpected) {
                String lsKey = INTEGSYS + lsStep + laRow[0] + "Controller";
                ScreenEntry loEntry = laKeys.get(lsKey);
                assertNotNull(lsKey, loEntry);
                assertEquals(lsKey, laRow[1], profileOf(loEntry));
            }
        }
    }

    @Test
    public void industryScreensShareTheGeneralLayoutsAndActions() {
        Map<String, ScreenEntry> laKeys = byKey();
        for (String lsStep : STEPS) {
            ScreenEntry loGeneral = laKeys.get(INTEGSYS + lsStep + "Controller");
            for (String lsIndustry : new String[]{"SPCar", "MC", "Car", "MP", "LP", "MonarchFood"}) {
                ScreenEntry loIndustry = laKeys.get(INTEGSYS + lsStep + lsIndustry + "Controller");
                assertEquals(loGeneral.getFxml(), loIndustry.getFxml());
                assertEquals(loGeneral.getActions().size(), loIndustry.getActions().size());
                assertTrue(loGeneral.getControllerClass().isAssignableFrom(loIndustry.getControllerClass()));
            }
        }
    }

    @Test
    public void profilesKeepTheIntegsysDifferences() {
        //print-outs as in each integsys copy
        assertEquals(PurchaseOrderStaticData.Printing_CARSp_MCSp_General, PurchaseOrderProfile.GENERAL.getPrintType());
        assertEquals(PurchaseOrderStaticData.Printing_CARSp_MCSp_General, PurchaseOrderProfile.SPARE_PARTS.getPrintType());
        assertEquals(PurchaseOrderStaticData.Printing_CAR_MC_MPUnit_Appliance, PurchaseOrderProfile.UNITS.getPrintType());
        assertEquals(PurchaseOrderStaticData.Printing_CAR_MC_MPUnit_Appliance, PurchaseOrderProfile.UNITS_BARCODE.getPrintType());
        assertEquals(PurchaseOrderStaticData.Printing_Pedritos, PurchaseOrderProfile.FOOD.getPrintType());
        //only General looks up projects; only Car has Pre-Owned
        for (PurchaseOrderProfile loProfile : PurchaseOrderProfile.values()) {
            assertEquals(loProfile.name(), loProfile == PurchaseOrderProfile.GENERAL, loProfile.hasProjectLookup());
            assertEquals(loProfile.name(), loProfile == PurchaseOrderProfile.UNITS_PRE_OWNED, loProfile.hasPreOwned());
        }
        //MC / Car pick items by brand and model; MP / Appliances by barcode and brand / model
        assertFalse(PurchaseOrderProfile.UNITS.hasBarcode());
        assertTrue(PurchaseOrderProfile.UNITS.searchesBrandModel());
        assertTrue(PurchaseOrderProfile.UNITS_BARCODE.hasBarcode());
        assertTrue(PurchaseOrderProfile.UNITS_BARCODE.searchesBrandModel());
        assertFalse(PurchaseOrderProfile.GENERAL.searchesBrandModel());
        assertFalse(PurchaseOrderProfile.SPARE_PARTS.isUnits());
    }

    @Test
    public void quantities() {
        assertEquals(12.0, PurchaseOrderProfile.GENERAL.parseQuantity("12.75"), 0);
        assertEquals("12", PurchaseOrderProfile.GENERAL.formatQuantity(12));
        assertEquals(1234.5, PurchaseOrderProfile.FOOD.parseQuantity("1,234.50"), 0.0001);
        assertEquals("1,234.50", PurchaseOrderProfile.FOOD.formatQuantity(1234.5));
        assertEquals(0, PurchaseOrderProfile.FOOD.parseQuantity(""), 0);
        assertEquals(0, PurchaseOrderProfile.GENERAL.parseQuantity("abc"), 0);
    }
}
