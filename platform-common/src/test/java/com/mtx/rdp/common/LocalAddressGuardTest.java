package com.mtx.rdp.common;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LocalAddressGuardTest {

    @Test
    void localProcessRejectsCompanyBackendAndIgnoresBlankOptionalAddresses() {
        Map<String, String> values = new HashMap<>();
        values.put("mtx.rdp.ods.ingestion.doris-be-allowlist", "127.0.0.1:8040,192.168.1.52:8040");
        PlatformConfigurationException failure = assertThrows(
                PlatformConfigurationException.class,
                () -> LocalAddressGuard.requireLocalProcess(DevelopmentPlacement.LOCAL, values::get));
        assertEquals("local 的 ODS Doris BE 只能使用 127.0.0.1", failure.getMessage());

        values.put("mtx.rdp.ods.ingestion.doris-be-allowlist", "127.0.0.1:8040");
        assertDoesNotThrow(() -> LocalAddressGuard.requireLocalProcess(DevelopmentPlacement.LOCAL, values::get));
        assertDoesNotThrow(() -> LocalAddressGuard.requireLocalProcess(DevelopmentPlacement.COMPANY, key -> "192.168.1.50"));
    }

    @Test
    void optionalBlankAddressIsNotTreatedAsCompany() {
        assertDoesNotThrow(() -> LocalAddressGuard.requireOptionalHost("Doris Writer FE", " "));
        assertDoesNotThrow(() -> LocalAddressGuard.requireOptionalEndpoint("Doris Writer BE", null));
    }
}
