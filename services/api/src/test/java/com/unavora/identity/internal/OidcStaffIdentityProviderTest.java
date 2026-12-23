package com.unavora.identity.internal;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OidcStaffIdentityProviderTest {

    private static final String POOL = "https://cognito-idp.eu-west-1.amazonaws.com/eu-west-1_Example1";

    private static boolean secondFactor(Map<String, Object> claims, boolean enforced) {
        return new StaffIdentityProvider.VerifiedIdentity("s", OidcStaffIdentityProvider.authMethods(claims, enforced), "t").hasSecondFactor();
    }

    private static OidcStaffIdentityProvider provider(String issuer, boolean enforced) {
        return new OidcStaffIdentityProvider(issuer, "id", "secret", "https://site.example.test/cb", null, enforced);
    }

    @Test
    void withoutTheSettingOnlyTheTokenProvesASecondFactor() {
        assertFalse(secondFactor(Map.of("sub", "s"), false));
        assertFalse(secondFactor(Map.of("amr", List.of("pwd")), false));
        assertTrue(secondFactor(Map.of("amr", List.of("pwd", "otp")), false));
    }

    @Test
    void aPoolThatRequiresMfaCountsForItsOwnUsersOnly() {
        assertTrue(secondFactor(Map.of("sub", "s"), true));
        assertFalse(secondFactor(Map.of("identities", List.of(Map.of("providerName", "Google"))), true));
        assertEquals(List.of("pwd", "mfa"), List.copyOf(OidcStaffIdentityProvider.authMethods(Map.of("amr", List.of("pwd")), true)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:8180/realms/unavora-dev", "https://accounts.google.com",
            "https://cognito-idp.eu-west-1.amazonaws.com.example.test/pool", "http://cognito-idp.eu-west-1.amazonaws.com/pool"})
    void theSettingIsRefusedForAnyOtherProvider(String issuer) {
        assertThrows(IllegalStateException.class, () -> provider(issuer, true));
        assertDoesNotThrow(() -> provider(issuer, false));
    }

    @Test
    void theSettingIsAcceptedForACognitoPool() {
        assertDoesNotThrow(() -> provider(POOL, true));
    }
}
