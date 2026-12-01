package com.mtx.rdp.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class RuntimeEnvironmentTest {

    @Test
    void mapsProfilesToEnvironmentNamespaces() {
        assertEquals(RuntimeEnvironment.NAMESPACE_DEVELOPMENT,
                RuntimeEnvironment.requiredNamespace(List.of("development")));
        assertEquals(RuntimeEnvironment.NAMESPACE_DEVELOPMENT,
                RuntimeEnvironment.requiredNamespace(List.of("company")));
        assertEquals(RuntimeEnvironment.NAMESPACE_DEVELOPMENT,
                RuntimeEnvironment.requiredNamespace(List.of("local")));
        assertEquals(RuntimeEnvironment.NAMESPACE_TEST,
                RuntimeEnvironment.requiredNamespace(List.of("test")));
        assertEquals(RuntimeEnvironment.NAMESPACE_PRODUCTION,
                RuntimeEnvironment.requiredNamespace(List.of("production")));
    }

    @Test
    void localFallbackIsOnlyForOneWorkstationProfile() {
        assertTrue(RuntimeEnvironment.localFallbackPermitted(List.of("company")));
        assertTrue(RuntimeEnvironment.localFallbackPermitted(List.of("local", "debug")));
        assertFalse(RuntimeEnvironment.localFallbackPermitted(List.of("development")));
        assertFalse(RuntimeEnvironment.localFallbackPermitted(List.of("test")));
        assertFalse(RuntimeEnvironment.localFallbackPermitted(List.of("production")));
        assertFalse(RuntimeEnvironment.localFallbackPermitted(List.of("company", "local")));
        assertFalse(RuntimeEnvironment.localFallbackPermitted(List.of()));
        assertTrue(RuntimeEnvironment.singleWorkstationProfile("company"));
        assertTrue(RuntimeEnvironment.singleWorkstationProfile("local"));
        assertFalse(RuntimeEnvironment.singleWorkstationProfile("company,development"));
        assertFalse(RuntimeEnvironment.singleWorkstationProfile("development"));
        assertFalse(RuntimeEnvironment.singleWorkstationProfile("  "));
        assertNull(RuntimeEnvironment.deploymentProfile(List.of("local")));
        assertEquals("development", RuntimeEnvironment.deploymentProfile(List.of("development")));
    }

    @Test
    void localRequiresExplicitFallbackAndCompanyDoesNot() {
        String previous = System.getProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
        try {
            if (System.getenv(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE) == null) {
                PlatformConfigurationException failure = assertThrows(
                        PlatformConfigurationException.class,
                        () -> RuntimeEnvironment.requireExplicitLocalFallback("local"));
                assertEquals(RuntimeEnvironment.LOCAL_ISOLATION_REQUIRED, failure.getMessage());
            }
            RuntimeEnvironment.requireExplicitLocalFallback("company");
            RuntimeEnvironment.requireExplicitLocalFallback("company,local");
            RuntimeEnvironment.requireExplicitLocalFallback(" ");
            System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, "true");
            RuntimeEnvironment.requireExplicitLocalFallback("local");
            assertTrue(RuntimeEnvironment.exactlyLocal("local"));
            assertFalse(RuntimeEnvironment.exactlyLocal("company"));
            assertFalse(RuntimeEnvironment.exactlyLocal("local,company"));
        } finally {
            if (previous == null) {
                System.clearProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE);
            } else {
                System.setProperty(RuntimeEnvironment.LOCAL_FALLBACK_VARIABLE, previous);
            }
        }
    }

    @Test
    void rejectsMixedProfiles() {
        assertThrows(PlatformConfigurationException.class,
                () -> RuntimeEnvironment.requiredNamespace(List.of("development", "company")));
        assertThrows(PlatformConfigurationException.class,
                () -> RuntimeEnvironment.deploymentProfile(List.of("test", "production")));
    }
}
