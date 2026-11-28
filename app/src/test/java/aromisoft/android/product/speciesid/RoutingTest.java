package aromisoft.android.product.speciesid;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import aromisoft.android.product.speciesid.engine.IdResult;
import aromisoft.android.product.speciesid.engine.Identifier;
import aromisoft.android.product.speciesid.engine.PersonalMemory;
import aromisoft.android.product.speciesid.hybrid.Routing;
import aromisoft.android.product.speciesid.hybrid.Routing.Agreement;

/** Hybrid routing: which cases stay on the phone, and how Nano's answer relates to the cloud's. */
public class RoutingTest {

    private final Identifier id = new Identifier(TestPacks.axes(4, 6), TestPacks.list(
            TestPacks.sp(0, "Viola a", 10, 1),
            TestPacks.sp(1, "Viola b", 10, 1),
            TestPacks.sp(2, "Rosa c", 20, 1),
            TestPacks.sp(3, "Pinus d", 30, 2)), null, null, TestPacks.cfg(0.85, 0.6, 0.5));

    @Test
    public void speciesLevelIsEasyGenusLevelIsHard() {
        IdResult sure = id.identifyCell(TestPacks.unit(1, 0.1f, 0, 0, 0, 0), -1, 0);
        assertEquals(IdResult.Level.SPECIES, sure.level);
        assertTrue(Routing.isEasy(sure, false));
        assertFalse(Routing.isEasy(sure, true));   // a two-way pair is never "easy"

        IdResult unsure = id.identifyCell(TestPacks.unit(1, 1, 0, 0, 0.3f, 0), -1, 0);
        assertEquals(IdResult.Level.GENUS, unsure.level);
        assertFalse(Routing.isEasy(unsure, false));

        PersonalMemory m = new PersonalMemory(6);
        m.add(1, TestPacks.unit(1, 1, 0, 0, 0.32f, 0));
        IdResult learned = id.identifyCell(TestPacks.unit(1, 1, 0, 0, 0.3f, 0), -1, 0, m);
        assertTrue(Routing.isEasy(learned, false));   // a learned plant stays on the phone
    }

    @Test
    public void agreementBetweenNanoAndCloud() {
        int[] shown = {0, 1, 2};
        assertEquals(Agreement.AGREE, Routing.agreement(true, 2, shown, 1));
        assertEquals(Agreement.NANO_OTHER, Routing.agreement(true, 1, shown, 1));
        assertEquals(Agreement.NANO_OTHER, Routing.agreement(true, 1, shown, -1));
        assertEquals(Agreement.NANO_NONE, Routing.agreement(true, 0, shown, 2));
        assertEquals(Agreement.CONSISTENT, Routing.agreement(true, 0, shown, 3));
        assertEquals(Agreement.CONSISTENT, Routing.agreement(true, 0, shown, -1));
        assertEquals(Agreement.NO_OPINION, Routing.agreement(true, -1, shown, 1));
        assertEquals(Agreement.NO_OPINION, Routing.agreement(true, 4, shown, 1));
        // the quick check ran in the cloud (no Nano): not an independent opinion
        assertEquals(Agreement.NO_OPINION, Routing.agreement(false, 2, shown, 1));
    }
}
