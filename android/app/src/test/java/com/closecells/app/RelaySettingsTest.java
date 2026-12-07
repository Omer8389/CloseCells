package com.closecells.app;

import org.junit.Test;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public final class RelaySettingsTest {
    private static final String KEY = "fixture-family-key-0123456789";

    private static RelaySettings read(String text) throws IOException {
        return RelaySettings.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    public void roundTripForCustomHttpsOrigin() throws Exception {
        RelaySettings original = new RelaySettings("https://relay.example:8443/", KEY);
        RelaySettings restored = read(original.asText());
        assertEquals("https://relay.example:8443", restored.origin);
        assertEquals(KEY, restored.accessKey);
    }

    @Test
    public void distinguishesSharedSettingsFromInvitationsWithoutConsumingInput() throws Exception {
        RelaySettings original = new RelaySettings("https://relay.example", KEY);
        try (BufferedInputStream settings = new BufferedInputStream(
                new ByteArrayInputStream(original.asText().getBytes(StandardCharsets.UTF_8)))) {
            assertTrue(RelaySettings.hasHeader(settings));
            assertEquals(KEY, RelaySettings.read(settings).accessKey);
        }

        byte[] invitation = "CloseCells/Invite/1\nexample".getBytes(StandardCharsets.UTF_8);
        try (BufferedInputStream invite = new BufferedInputStream(new ByteArrayInputStream(invitation))) {
            assertFalse(RelaySettings.hasHeader(invite));
            assertArrayEquals(invitation, invite.readAllBytes());
        }
    }

    @Test
    public void supportsTheExistingFamilySettingsFormat() throws Exception {
        RelaySettings settings = read("CloseCells 0.11 — İnternet aktarımı\r\n\r\n"
                + "HTTPS servis adresi\r\nhttps://relay.example\r\n\r\n"
                + "Aile erişim anahtarı\r\n" + KEY + "\r\n\r\nYalnızca ailenle paylaş.");
        assertEquals("https://relay.example", settings.origin);
        assertEquals(KEY, settings.accessKey);
    }

    @Test
    public void rejectsInsecureOrAmbiguousOrigins() {
        for (String value : new String[]{"http://relay.example", "https://a@relay.example",
                "https://relay.example/path", "https://relay.example?key=example", "https://relay.example:99999"}) {
            assertThrows(IOException.class, () -> new RelaySettings(value, KEY));
        }
    }

    @Test
    public void requiresOneAddressAndOneValidKey() throws Exception {
        String file = new RelaySettings("https://relay.example", KEY).asText();
        assertThrows(IOException.class, () -> read(file + "HTTPS servis adresi\nhttps://other.example\n"));
        assertThrows(IOException.class, () -> read(file.replace(KEY, "short")));
        assertThrows(IOException.class, () -> read(file + "x".repeat(4096)));
    }
}
