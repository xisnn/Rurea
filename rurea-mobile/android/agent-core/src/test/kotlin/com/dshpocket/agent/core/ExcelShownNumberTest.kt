package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExcelShownNumberTest {
    @Test fun aNumberIsShownTheWayItsCellShowsIt() {
        for ((value, format, shown) in listOf(
            Triple(12.0, "0.00", "12.00"), Triple(66.7, "0.00", "66.70"), Triple(1234567.891, "#,##0.00", "1,234,567.89"),
            Triple(0.125, "0%", "13%"), Triple(0.5, "0.0%", "50.0%"), Triple(12.0, "\"¥\"#,##0.00", "¥12.00"), Triple(12.0, "¥#,##0.00", "¥12.00"),
            Triple(12.0, "[$¥-804]#,##0", "¥12"), Triple(3.0, "0\"盒\"", "3盒"), Triple(-5.0, "$0.00", "-$5.00"), Triple(-5.0, "0.00;[Red]\\(0.00\\)", "(5.00)"),
            Triple(0.0, "0.00;-0.00;\"-\"", "-"), Triple(-0.001, "0.00", "0.00"), Triple(1.005, "0.00", "1.01"), Triple(7.0, "000", "007"), Triple(1.5, "0.0#", "1.5"),
            Triple(46389.0, "yyyy-mm-dd", "2027-01-02"), Triple(46389.0, "yyyy\"年\"m\"月\"d\"日\"", "2027年1月2日"), Triple(46389.604166667, "yyyy/m/d h:mm", "2027/1/2 14:30"),
            Triple(0.604166667, "h:mm AM/PM", "2:30 PM"), Triple(0.5, "h:mm:ss", "12:00:00"),
        )) assertEquals("$value $format", shown, ExcelShownNumber.text(value, format))
    }

    @Test fun whatIsNotUnderstoodStaysAPlainNumber() {
        for (format in listOf(null, "General", "@", "[h]:mm", "[>100]0.00", "0.00E+00", "000-0000", "d-mmm-yy", "#,##0,", "\"half")) assertEquals("$format", "59.7", ExcelShownNumber.text(59.7, format))
        assertEquals("a day that never was", "12", ExcelShownNumber.text(12.0, "yyyy-mm-dd"))
    }
}
