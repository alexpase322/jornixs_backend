package com.apv.chronotrack.payroll;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class UsAddressTest {

    @Test
    void parsesStreetCityStateZip() {
        UsAddress a = UsAddress.parse("123 Main St, Miami, FL 33101, USA");
        assertEquals("123 Main St", a.street());
        assertEquals("Miami", a.city());
        assertEquals("FL", a.state());
        assertEquals("33101", a.zip());
    }

    @Test
    void keepsSuiteWithTheStreet() {
        UsAddress a = UsAddress.parse("123 Main St, Suite 4, Orlando, fl 32801-1234");
        assertEquals("123 Main St, Suite 4", a.street());
        assertEquals("Orlando", a.city());
        assertEquals("FL", a.state());
        assertEquals("32801-1234", a.zip());
    }

    @Test
    void unrecognizedTextStaysOnTheStreetLine() {
        UsAddress a = UsAddress.parse("Calle 5 # 10-20 Neiva");
        assertEquals("Calle 5 # 10-20 Neiva", a.street());
        assertEquals("", a.city());
    }

    @Test
    void buildsFromSeparateLines() {
        UsAddress a = UsAddress.of("45 Ocean Dr", "Tampa, FL 33602");
        assertEquals("45 Ocean Dr", a.street());
        assertEquals("Tampa", a.city());
        assertEquals("FL", a.state());
        assertEquals("33602", a.zip());
        assertEquals("Tampa, FL 33602", a.cityStateZip());
    }
}
