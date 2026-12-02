package com.novibe.dns.cloudflare;

import com.novibe.common.DnsTaskRunner;
import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.data_sources.HostsOverrideListsLoader;
import com.novibe.common.exception.UserInputException;
import com.novibe.common.util.DonorDnsUtils;
import com.novibe.common.util.EnvParser;
import com.novibe.common.util.Log;
import com.novibe.dns.cloudflare.http.dto.response.list.GatewayListDto;
import com.novibe.dns.cloudflare.http.dto.response.rule.GatewayRuleDto;
import com.novibe.dns.cloudflare.service.CloudflareListPlanner;
import com.novibe.dns.cloudflare.service.GoogleAiRouteSelector;
import com.novibe.dns.cloudflare.service.ListService;
import com.novibe.dns.cloudflare.service.RulePrecedenceCounter;
import com.novibe.dns.cloudflare.service.RuleService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class CloudflareTaskRunner extends DnsTaskRunner<CloudflarePlan> {

    private static final int CLOUDFLARE_DNS_POLICY_LIMIT = 500;
    private static final Set<String> GOOGLE_AI_SECTIONS = Set.of("Google AI", "Google Gemini AI");
    private static final List<String> GEMINI_WEB_DOMAINS = List.of(
            "gemini.google.com",
            "geminiweb-pa.clients6.google.com",
            "geminiweb-pa.clients.google.com"
    );
    // Keep the GitHub Actions choices in sync with these DnsConfUI donor presets.
    private static final Map<String, String> GOOGLE_AI_DOH_PRESETS = Map.ofEntries(
            Map.entry("geohide-ru", "https://geohide.ru/dns-query"),
            Map.entry("geohide-eu", "https://eu.geohide.ru/dns-query"),
            Map.entry("geohide-us", "https://us.geohide.ru/dns-query"),
            Map.entry("comss", "https://dns.comss.one/dns-query"),
            Map.entry("magicdns", "https://dns.magicdns.ru/dns-query"),
            Map.entry("bezmezhau", "https://dns.bezmezhau.com/dns-query"),
            Map.entry("wlrus", "https://dns.wlrus.cfd/dns-query"),
            Map.entry("malw", "https://dns.malw.link/dns-query"),
            Map.entry("dagami", "https://dns.dagami.ru/dns-query"),
            Map.entry("dns-ai", "https://dns.dns-ai.ru/dns-query"),
            Map.entry("zapret", "https://dns.zapret.moe/dns-query"),
            Map.entry("xbox-dns", "https://xbox-dns.ru/dns-query")
    );

    private final ListService listService;
    private final RuleService ruleService;
    private final CloudflareListPlanner listPlanner;
    private final GoogleAiRouteSelector googleAiRouteSelector;

    @Override
    public String providerName() {
        return "Cloudflare";
    }

    @Override
    protected void greetingMessage() {
        Log.global("Planning Profile " + dnsProfile.number() + " (CLOUDFLARE)");
        Log.common("New lists and disabled rules are created and verified before the previous generation is removed.");
    }

    @Override
    protected CloudflarePlan plan() {
        List<String> blockSources = EnvParser.parse(settings.block());
        List<String> redirectSources = EnvParser.parse(settings.redirect());
        boolean googleAiOnly = settings.cloudflareGoogleAiOnly();
        String googleAiSource = settings.googleAiIpSource();
        String googleAiDoh = switch (googleAiSource) {
            case "", "hosts" -> null;
            default -> GOOGLE_AI_DOH_PRESETS.getOrDefault(googleAiSource, googleAiSource);
        };

        if (googleAiOnly && redirectSources.isEmpty()) {
            throw UserInputException.noStackTrace(
                    "CLOUDFLARE_GOOGLE_AI_ONLY requires a REDIRECT source containing a supported Google AI section."
            );
        }
        if (!googleAiOnly && (blockSources.isEmpty() || redirectSources.isEmpty()) && !settings.allowClear()) {
            throw UserInputException.noStackTrace(
                    "Cloudflare replaces both BLOCK and REDIRECT settings. Set ALLOW_CLEAR=true to explicitly clear an omitted setting."
            );
        }

        List<String> rawBlocks = googleAiOnly ? List.of() : blockListsLoader.fetchWebsites(blockSources);
        HostsOverrideListsLoader.PrioritizedOverrides loadedRedirects =
                overrideListsLoader.fetchWebsitesWithPrioritySections(redirectSources, GOOGLE_AI_SECTIONS);
        Set<String> priorityDomains = new HashSet<>(loadedRedirects.priorityDomains());
        if (googleAiDoh != null) priorityDomains.addAll(GEMINI_WEB_DOMAINS);
        List<BypassRoute> rawRedirects = new ArrayList<>(loadedRedirects.routes().stream()
                .filter(route -> !googleAiOnly || priorityDomains.contains(route.website()))
                .toList());

        if (dnsProfile.donorDns() != null) {
            List<BypassRoute> donorRoutes = googleAiSource.isEmpty() ? rawRedirects : rawRedirects.stream()
                    .filter(route -> !priorityDomains.contains(route.website()))
                    .toList();
            if (!donorRoutes.isEmpty()) {
                Log.step("Replace domain IPs via the configured donor DNS");
                DonorDnsUtils.replaceIPs(donorRoutes, dnsProfile);
            }
        }

        List<String> blocks = listPlanner.normalizeBlocks(rawBlocks);
        List<BypassRoute> priorityCandidates = rawRedirects.stream()
                .filter(route -> priorityDomains.contains(route.website()))
                .toList();
        List<BypassRoute> priorityRedirects;
        try {
            priorityRedirects = googleAiDoh == null
                    ? listPlanner.normalizePriorityRedirects(googleAiRouteSelector.select(
                            priorityCandidates, EnvParser.parse(settings.googleAiPreferredIps())))
                    : planGeminiDonor(googleAiSource, googleAiDoh, priorityDomains);
        } catch (GoogleAiRouteSelector.NoHealthyEndpointException exception) {
            if (!googleAiOnly) throw exception;
            Log.warning(exception.getMessage());
            return new CloudflarePlan(List.of(), List.of(), List.of(), true, false, true);
        }
        List<BypassRoute> regularRedirects = googleAiDoh == null ? rawRedirects : rawRedirects.stream()
                .filter(route -> !priorityDomains.contains(route.website()))
                .toList();
        List<BypassRoute> redirects = googleAiOnly
                ? priorityRedirects
                : listPlanner.includePriorityRedirects(
                        listPlanner.normalizeRedirects(regularRedirects), priorityRedirects
                );

        if (!googleAiOnly && !blockSources.isEmpty() && blocks.isEmpty()) {
            throw UserInputException.noStackTrace(
                    "BLOCK sources produced no valid Cloudflare domains after normalization; existing configuration was preserved."
            );
        }
        if (!redirectSources.isEmpty() && redirects.isEmpty()) {
            throw UserInputException.noStackTrace(
                    "REDIRECT sources produced no valid Cloudflare routes after normalization; existing configuration was preserved."
            );
        }
        if (googleAiOnly && priorityRedirects.isEmpty()) {
            throw UserInputException.noStackTrace(
                    "No valid domains were found under a supported Google AI section; existing Cloudflare configuration was preserved."
            );
        } else if (!redirectSources.isEmpty() && priorityRedirects.isEmpty()) {
            Log.fail("No supported Google AI section was found in REDIRECT sources; no priority redirects were planned.");
        } else if (!priorityRedirects.isEmpty()) {
            Log.common("Google AI priority layer: %s domains".formatted(priorityRedirects.size()));
        }
        if (googleAiOnly) {
            Log.common("CLOUDFLARE_GOOGLE_AI_ONLY: only Google AI overrides will remain; unmatched DNS uses Cloudflare's default resolver.");
        }

        return new CloudflarePlan(
                blocks,
                redirects,
                priorityRedirects,
                googleAiOnly,
                googleAiOnly || blockSources.isEmpty() || redirectSources.isEmpty(),
                false
        );
    }

    private List<BypassRoute> planGeminiDonor(String source, String doh, Set<String> priorityDomains) {
        String sourceLabel = GOOGLE_AI_DOH_PRESETS.containsKey(source) ? source : "custom";
        Log.step("Resolve Gemini web candidate IPs via " + sourceLabel + " DoH");
        List<BypassRoute> candidates = DonorDnsUtils.resolveGoogleAiCandidates(GEMINI_WEB_DOMAINS, doh);
        if (candidates.isEmpty()) {
            throw new GoogleAiRouteSelector.NoHealthyEndpointException(
                    "Selected DoH source did not return usable IPs for every Gemini web domain.");
        }
        // The donor must pass a live probe; prior hosts-file preferences do not qualify it.
        List<BypassRoute> gemini = googleAiRouteSelector.select(candidates, List.of());
        Set<String> otherDomains = new HashSet<>(priorityDomains);
        otherDomains.removeAll(GEMINI_WEB_DOMAINS);
        List<BypassRoute> preserved = ruleService.activeInlineOverrides(otherDomains);
        Log.common("Gemini donor: %s domains selected; %s other Google AI overrides carried forward."
                .formatted(gemini.size(), preserved.size()));
        List<BypassRoute> routes = new ArrayList<>(gemini);
        routes.addAll(preserved);
        return listPlanner.normalizePriorityRedirects(routes);
    }

    @Override
    protected void apply(CloudflarePlan plan) {
        List<GatewayRuleDto> allExistingRules = ruleService.obtainExistingRules();
        List<GatewayRuleDto> oldRules = ruleService.managedRules(allExistingRules);
        if (plan.preservesExistingConfiguration()) {
            if (!ruleService.hasActiveGeminiOverride(oldRules)) {
                throw new IllegalStateException("No verified replacement and no active DnsConf Gemini override to retain.");
            }
            Log.warning("Google AI update deferred. Retained existing Cloudflare rules without writes. "
                    + "Gemini availability has not been verified.");
            return;
        }
        List<GatewayListDto> oldLists = listService.obtainManagedLists();
        RulePrecedenceCounter precedence = RulePrecedenceCounter.providePrecedenceCounter(allExistingRules);

        Map<String, List<String>> redirectsByIp = listPlanner.redirectDomainsByIp(plan.redirects());
        if (plan.googleAiOnly() && oldLists.isEmpty()
                && ruleService.matchesDesiredOverrides(redirectsByIp, oldRules)) {
            Log.common("Google AI configuration is unchanged; no Cloudflare writes were made.");
            return;
        }
        int desiredRuleCount = (plan.blocks().isEmpty() ? 0 : 1)
                + ruleService.requiredOverrideRuleCount(redirectsByIp);
        boolean fullGenerationFits = allExistingRules.size() + desiredRuleCount <= CLOUDFLARE_DNS_POLICY_LIMIT;
        refreshGoogleAiFirst(plan, oldRules, fullGenerationFits);

        if (!fullGenerationFits) {
            Log.common("Full Cloudflare generation needs %s temporary DNS policy slots, but only %s are available."
                    .formatted(desiredRuleCount,
                            Math.max(0, CLOUDFLARE_DNS_POLICY_LIMIT - allExistingRules.size())));
            Log.common("Google AI was refreshed first; other managed rules and lists were preserved from the previous generation.");
            return;
        }

        List<GatewayListDto> newLists = new ArrayList<>();
        List<RuleService.CreatedRule> newRules = new ArrayList<>();

        try {
            if (!plan.blocks().isEmpty()) {
                List<GatewayListDto> blockLists = listService.createNewBlockLists(plan.blocks());
                newLists.addAll(blockLists);
                newRules.add(ruleService.createBlockingRule(blockLists, precedence.next()));
            }

            if (!redirectsByIp.isEmpty()) {
                for (Map.Entry<String, List<String>> entry : redirectsByIp.entrySet()) {
                    newRules.addAll(ruleService.createOverrideRules(entry.getValue(), entry.getKey(), precedence));
                }
            }

            ruleService.activateRules(newRules);
        } catch (RuntimeException creationFailure) {
            rollbackNewGeneration(newRules, newLists, creationFailure);
            throw creationFailure;
        }

        Log.step("New Cloudflare generation is active; removing previous managed rules");
        ruleService.removeRules(oldRules);
        Log.step("Removing previous managed lists");
        listService.removeLists(oldLists);
        Log.common("Cloudflare summary: created %s lists and %s rules; removed %s old lists and %s old rules"
                .formatted(newLists.size(), newRules.size(), oldLists.size(), oldRules.size()));
    }

    private void refreshGoogleAiFirst(CloudflarePlan plan,
                                      List<GatewayRuleDto> oldRules,
                                      boolean fullGenerationFits) {
        if (plan.priorityRedirects().isEmpty()) return;

        Map<String, List<String>> priorityByIp = listPlanner.redirectDomainsByIp(plan.priorityRedirects());
        int requiredSlots = ruleService.requiredOverrideRuleCount(priorityByIp);
        if (oldRules.size() < requiredSlots && fullGenerationFits) {
            Log.common("Google AI will be installed as part of the first full generation; no reusable managed slots exist yet.");
            return;
        }
        RuleService.PriorityUpdateResult result = ruleService.refreshPriorityOverrides(priorityByIp, oldRules);
        Log.common("Google AI priority refresh: %s desired rules applied across %s existing slots."
                .formatted(result.desiredRules(), result.refreshedSlots()));
        if (result.borrowedSlots() > 0) {
            Log.common("Google AI priority used %s slots previously assigned to lower-priority managed rules."
                    .formatted(result.borrowedSlots()));
        }
    }

    private void rollbackNewGeneration(List<RuleService.CreatedRule> rules,
                                       List<GatewayListDto> lists,
                                       RuntimeException originalFailure) {
        Log.fail("Cloudflare replacement failed; rolling back the new generation and preserving the previous one.");
        try {
            ruleService.removeCreatedRules(rules);
        } catch (RuntimeException rollbackFailure) {
            originalFailure.addSuppressed(rollbackFailure);
        }
        try {
            listService.removeLists(lists);
        } catch (RuntimeException rollbackFailure) {
            originalFailure.addSuppressed(rollbackFailure);
        }
    }

    @Override
    protected void finishMessage() {
        Log.global("Profile " + dnsProfile.number() + " (Cloudflare) set up successfully");
    }
}
