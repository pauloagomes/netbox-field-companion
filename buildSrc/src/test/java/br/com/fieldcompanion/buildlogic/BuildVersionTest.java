package br.com.fieldcompanion.buildlogic;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class BuildVersionTest {
    @Test public void computesCodeAndPreservesName() {
        assertEquals(new BuildVersion("0.2.0", 200), BuildVersion.parse("0.2.0"));
        assertEquals(199, BuildVersion.parse("0.1.99").code());
        assertEquals(201, BuildVersion.parse("0.2.1").code());
        assertEquals(19_999, BuildVersion.parse("1.99.99").code());
        assertEquals(20_000, BuildVersion.parse("2.0.0").code());
    }

    @Test public void rejectsOversizedMinorAndPatch() {
        assertThrows(IllegalArgumentException.class, () -> BuildVersion.parse("0.100.0"));
        assertThrows(IllegalArgumentException.class, () -> BuildVersion.parse("0.0.100"));
    }

    @Test public void rejectsMissingMalformedAndOutOfRangeVersions() {
        for (var invalid : new String[]{null, "", "0.02.0", "v0.2.0", "0.2", "0.2.0-alpha", "0.0.0",
                "214748.36.48", "9999999999999.0.0"}) {
            assertThrows(IllegalArgumentException.class, () -> BuildVersion.parse(invalid));
        }
        assertEquals(Integer.MAX_VALUE, BuildVersion.parse("214748.36.47").code());
    }
}
