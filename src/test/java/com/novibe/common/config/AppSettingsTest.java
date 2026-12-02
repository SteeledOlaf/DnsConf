package com.novibe.common.config;

import com.novibe.common.exception.UserInputException;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AppSettingsTest {

    @Test
    void parsesSafetyFlagsAndRedactsSecrets() {
        Map<String, String> env = new HashMap<>(Map.of(
                "DNS", "CLOUDFLARE",
                "CLIENT_ID", "account",
                "AUTH_SECRET", "secret",
                "CLOUDFLARE_GOOGLE_AI_ONLY", "true",
                "ALLOW_CLEAR", "true",
                "DRY_RUN", "true"
        ));
        env.put("CLOUDFLARE_GOOGLE_AI_PREFERRED_IPS", "159.194.200.33");
        env.put("CLOUDFLARE_GOOGLE_AI_IP_SOURCE", " xbox-dns ");

        AppSettings settings = AppSettings.from(env);

        assertTrue(settings.allowClear());
        assertTrue(settings.cloudflareGoogleAiOnly());
        assertTrue(settings.dryRun());
        assertEquals("159.194.200.33", settings.googleAiPreferredIps());
        assertEquals("xbox-dns", settings.googleAiIpSource());
        assertFalse(settings.toString().contains("secret"));
        assertFalse(settings.toString().contains("account"));
    }

    @Test
    void requiresCredentials() {
        assertThrows(UserInputException.class, () -> AppSettings.from(Map.of("DNS", "NEXTDNS")));
    }
}
