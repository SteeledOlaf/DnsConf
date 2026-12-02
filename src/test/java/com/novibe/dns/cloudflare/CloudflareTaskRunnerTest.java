package com.novibe.dns.cloudflare;

import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.base_structures.DnsProfile;
import com.novibe.common.config.AppSettings;
import com.novibe.common.data_sources.ExcludeRedirectSettingsLoader;
import com.novibe.common.data_sources.HostsBlockListsLoader;
import com.novibe.common.data_sources.HostsOverrideListsLoader;
import com.novibe.common.service.ExcludeRedirectCheckService;
import com.novibe.common.util.DonorDnsUtils;
import com.novibe.dns.cloudflare.service.CloudflareListPlanner;
import com.novibe.dns.cloudflare.service.GoogleAiRouteSelector;
import com.novibe.dns.cloudflare.service.OwnershipMarker;
import com.novibe.dns.cloudflare.service.RuleService;
import com.novibe.dns.cloudflare.http.dto.response.rule.GatewayRuleDto;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class CloudflareTaskRunnerTest {

    @Test
    void deferredUpdateReadsExistingRuleWithoutWritingAndFailsIfThereIsNothingToKeep() {
        RuleService rules = mock(RuleService.class);
        GatewayRuleDto current = new GatewayRuleDto();
        List<GatewayRuleDto> existing = List.of(current);
        when(rules.obtainExistingRules()).thenReturn(existing);
        when(rules.managedRules(existing)).thenReturn(existing);
        when(rules.hasActiveGeminiOverride(existing)).thenReturn(true, false);
        CloudflareTaskRunner runner = new CloudflareTaskRunner(null, rules, null, null);
        CloudflarePlan deferred = new CloudflarePlan(List.of(), List.of(), List.of(), true, false, true);

        runner.apply(deferred);
        assertThrows(IllegalStateException.class, () -> runner.apply(deferred));

        verify(rules, times(2)).obtainExistingRules();
        verify(rules, times(2)).managedRules(existing);
        verify(rules, times(2)).hasActiveGeminiOverride(existing);
        verifyNoMoreInteractions(rules);
    }

    @Test
    void googleAiOnlyModePlansNoBlocksOrOtherRedirects() {
        AppSettings settings = new AppSettings(
                "cloudflare", "account", "secret", "block-source", "redirect-source", null, null,
                true, false, false, "owner"
        );
        DnsProfile profile = new DnsProfile("CLOUDFLARE", "account", "secret", 1, null);
        OwnershipMarker marker = new OwnershipMarker(
                profile, settings, "11111111-1111-4111-8111-111111111111"
        );
        CloudflareListPlanner planner = new CloudflareListPlanner(
                new ExcludeRedirectCheckService(new ExcludeRedirectSettingsLoader(settings)), marker
        );
        GoogleAiRouteSelector selector = new GoogleAiRouteSelector() {
            @Override
            public List<BypassRoute> select(List<BypassRoute> routes, List<String> preferredIps) {
                assertEquals(List.of("192.0.2.1", "192.0.2.3"), routes.stream().map(BypassRoute::ip).toList());
                assertTrue(routes.stream().allMatch(route -> route.website().equals("gemini.google.com")));
                return List.of(routes.getLast());
            }
        };
        CloudflareTaskRunner runner = new CloudflareTaskRunner(null, null, planner, selector);
        runner.setSettings(settings);
        runner.setDnsProfile(profile);
        runner.setBlockListsLoader(new FailingBlockLoader());
        runner.setOverrideListsLoader(new FixedOverrideLoader());

        CloudflarePlan plan = runner.plan();

        assertTrue(plan.googleAiOnly());
        assertTrue(plan.clearsConfiguration());
        assertTrue(plan.blocks().isEmpty());
        assertEquals(List.of("gemini.google.com"),
                plan.redirects().stream().map(BypassRoute::website).toList());
        assertEquals(plan.priorityRedirects(), plan.redirects());
        assertEquals("192.0.2.3", plan.redirects().getFirst().ip());
    }

    @Test
    void explicitDohOnlyReplacesGeminiWebAndKeepsOtherActiveAiOverrides() {
        AppSettings settings = AppSettings.from(Map.of(
                "DNS", "cloudflare", "CLIENT_ID", "account", "AUTH_SECRET", "secret",
                "REDIRECT", "redirect-source", "CLOUDFLARE_GOOGLE_AI_ONLY", "true",
                "CLOUDFLARE_GOOGLE_AI_IP_SOURCE", "magicdns"
        ));
        RuleService rules = mock(RuleService.class);
        GoogleAiRouteSelector selector = mock(GoogleAiRouteSelector.class);
        HostsOverrideListsLoader loader = mock(HostsOverrideListsLoader.class);
        CloudflareListPlanner planner = new CloudflareListPlanner(null, null);
        CloudflareTaskRunner runner = new CloudflareTaskRunner(null, rules, planner, selector);
        runner.setSettings(settings);
        runner.setDnsProfile(new DnsProfile("CLOUDFLARE", "account", "secret", 1, null));
        runner.setOverrideListsLoader(loader);

        BypassRoute currentNotebook = new BypassRoute("192.0.2.1", "notebooklm.google.com");
        when(loader.fetchWebsitesWithPrioritySections(anyList(), anySet())).thenReturn(
                new HostsOverrideListsLoader.PrioritizedOverrides(List.of(currentNotebook),
                        Set.of(currentNotebook.website())));
        when(rules.activeInlineOverrides(Set.of(currentNotebook.website()))).thenReturn(List.of(currentNotebook));
        List<String> geminiDomains = List.of("gemini.google.com", "geminiweb-pa.clients6.google.com",
                "geminiweb-pa.clients.google.com");
        List<BypassRoute> newGemini = geminiDomains.stream().map(domain -> new BypassRoute("192.0.2.3", domain)).toList();
        when(selector.select(newGemini, List.of())).thenReturn(newGemini);

        try (var donor = mockStatic(DonorDnsUtils.class)) {
            donor.when(() -> DonorDnsUtils.resolveGoogleAiCandidates(geminiDomains,
                    "https://dns.magicdns.ru/dns-query")).thenReturn(newGemini);

            CloudflarePlan plan = runner.plan();
            assertEquals(4, plan.redirects().size());
            assertTrue(plan.redirects().containsAll(newGemini));
            assertTrue(plan.redirects().contains(currentNotebook));
        }
        verify(rules).activeInlineOverrides(Set.of(currentNotebook.website()));
        verifyNoMoreInteractions(rules);
    }

    private static final class FailingBlockLoader extends HostsBlockListsLoader {
        @Override
        public List<String> fetchWebsites(List<String> urls) {
            throw new AssertionError("BLOCK sources must not be loaded in Google AI-only mode");
        }
    }

    private static final class FixedOverrideLoader extends HostsOverrideListsLoader {
        @Override
        public PrioritizedOverrides fetchWebsitesWithPrioritySections(List<String> urls, Set<String> prioritySections) {
            assertEquals(Set.of("Google AI", "Google Gemini AI"), prioritySections);
            return new PrioritizedOverrides(List.of(
                    new BypassRoute("192.0.2.1", "gemini.google.com"),
                    new BypassRoute("192.0.2.3", "gemini.google.com"),
                    new BypassRoute("192.0.2.2", "example.com")
            ), Set.of("gemini.google.com"));
        }
    }
}
