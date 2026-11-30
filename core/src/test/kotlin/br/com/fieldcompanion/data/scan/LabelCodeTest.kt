package br.com.fieldcompanion.data.scan

import org.junit.Assert.assertEquals
import org.junit.Test

class LabelCodeTest {

    @Test fun plainAssetTagSerialOrNameBecomesTheSearch() {
        assertEquals(LabelCode.Search("PAT-004512"), LabelCode.interpret("PAT-004512"))
        assertEquals(LabelCode.Search("FOC1234X0AB"), LabelCode.interpret("  FOC1234X0AB\n"))
        assertEquals(LabelCode.Search("SW-CORE-01"), LabelCode.interpret("SW-CORE-01"))
    }

    @Test fun symbologyPrefixAndControlCharactersAreRemoved() {
        assertEquals(LabelCode.Search("TAG-100"), LabelCode.interpret("]C1TAG-100"))
        assertEquals(LabelCode.Search("01 0950110153"), LabelCode.interpret("01\u001D0950110153")) // FNC1 separator
        assertEquals(LabelCode.Search("AP 1st floor"), LabelCode.interpret("AP\r\n1st\t\tfloor​"))
    }

    @Test fun emptyCodesAreNotSearched() {
        assertEquals(LabelCode.Empty, LabelCode.interpret(null))
        assertEquals(LabelCode.Empty, LabelCode.interpret(""))
        assertEquals(LabelCode.Empty, LabelCode.interpret(" \u001D\n "))
        assertEquals(LabelCode.Empty, LabelCode.interpret("]Q3"))
    }

    @Test fun linksAreNotSearched() {
        assertEquals(LabelCode.Link, LabelCode.interpret("https://netbox.example.test/dcim/devices/12/"))
        assertEquals(LabelCode.Link, LabelCode.interpret("http://example.test"))
        assertEquals(LabelCode.Link, LabelCode.interpret("www.example.test"))
    }

    @Test fun codesLongerThanNetBoxFieldsAreRejected() {
        assertEquals(LabelCode.Search("A".repeat(LabelCode.MAX_LENGTH)), LabelCode.interpret("A".repeat(LabelCode.MAX_LENGTH)))
        assertEquals(LabelCode.TooLong, LabelCode.interpret("A".repeat(LabelCode.MAX_LENGTH + 1)))
    }
}
