package com.closecells.app;

import android.content.SharedPreferences;

import org.junit.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public final class BackgroundStartReceiverTest {
    private final Map<String, Object> values = new HashMap<>();
    private final SharedPreferences state = (SharedPreferences) Proxy.newProxyInstance(
            SharedPreferences.class.getClassLoader(), new Class<?>[]{SharedPreferences.class},
            (proxy, method, args) -> switch (method.getName()) {
                case "getBoolean", "getString" -> values.getOrDefault((String) args[0], args[1]);
                default -> throw new AssertionError(method.getName());
            });

    @Test
    public void configuredRelayStartsOnlyWithConsent() {
        values.put(InternetRelay.ACCESS_KEY, "test-access");
        assertFalse(BackgroundStartReceiver.shouldStart(state));
        values.put(BackgroundStartReceiver.ALLOWED, true);
        assertTrue(BackgroundStartReceiver.shouldStart(state));
        values.put(BackgroundStartReceiver.ALLOWED, false);
        assertFalse(BackgroundStartReceiver.shouldStart(state));
    }

    @Test
    public void stoppedServiceAndDisabledRelayStayOff() {
        values.put(BackgroundStartReceiver.ALLOWED, true);
        values.put(InternetRelay.ACCESS_KEY, "test-access");
        values.put(BackgroundStartReceiver.USER_STOPPED, true);
        assertFalse(BackgroundStartReceiver.shouldStart(state));
        values.remove(BackgroundStartReceiver.USER_STOPPED);
        values.put(InternetRelay.ENABLED_KEY, false);
        assertFalse(BackgroundStartReceiver.shouldStart(state));
    }

    @Test
    public void previousP2PSessionCanResumeTheConfiguredRelay() {
        values.put(BackgroundStartReceiver.ALLOWED, true);
        values.put(InternetRelay.P2P_ONLY_KEY, true);
        assertFalse(BackgroundStartReceiver.shouldStart(state));
        values.put(InternetRelay.ACCESS_KEY, "test-access");
        assertTrue(BackgroundStartReceiver.shouldStart(state));
    }

    @Test
    public void matchingExistingRegistrationCanResumeTheRelay() {
        values.put(BackgroundStartReceiver.ALLOWED, true);
        values.put(PhoneDirectory.REGISTERED_ORIGIN, "https://other.example");
        assertFalse(BackgroundStartReceiver.shouldStart(state));
        values.put(PhoneDirectory.REGISTERED_ORIGIN, InternetRelay.origin(state));
        assertTrue(BackgroundStartReceiver.shouldStart(state));
    }
}
