package com.closecells.app;

import org.junit.Test;

import java.io.IOException;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class PhoneDirectoryTest {
    @Test
    public void numberKeepsCountryCodeAndRemovesDisplaySeparators() throws IOException {
        assertEquals("+905550001101", PhoneDirectory.number(" +90 (555) 000-11-01 "));
        assertEquals("+447700900112", PhoneDirectory.number("+44 7700.900112"));
    }

    @Test
    public void rejectsNationalNumbersExtensionsAndMalformedPrefixes() {
        assertThrows(IOException.class, () -> PhoneDirectory.number("0555 000 11 01"));
        assertThrows(IOException.class, () -> PhoneDirectory.number("+90 555 000 11 01 #9"));
        assertThrows(IOException.class, () -> PhoneDirectory.number("00905550001101"));
        assertThrows(IOException.class, () -> PhoneDirectory.number("+005550001101"));
        assertThrows(IOException.class, () -> PhoneDirectory.number("+1234567890123456"));
    }
}
