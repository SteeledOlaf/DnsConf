package com.novibe.common.util;

import com.novibe.common.base_structures.BypassRoute;
import com.novibe.common.base_structures.DnsProfile;
import com.novibe.common.exception.UserInputException;
import com.novibe.common.exception.ProfileSetupException;
import com.novibe.common.security.NetworkTargetPolicy;
import org.xbill.DNS.ARecord;
import org.xbill.DNS.Address;
import org.xbill.DNS.DohResolver;
import org.xbill.DNS.Lookup;
import org.xbill.DNS.Record;
import org.xbill.DNS.Resolver;
import org.xbill.DNS.SimpleResolver;
import org.xbill.DNS.TextParseException;
import org.xbill.DNS.Type;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.SequencedSet;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

public class DonorDnsUtils {

    public static void replaceIPs(List<BypassRoute> bypassRoutes, DnsProfile dnsProfile) {
        Resolver dnsResolver = getDnsResolver(dnsProfile.donorDns(), "DONOR_DNS", true);
        dnsResolver.setTimeout(Duration.ofSeconds(5));
        try (ExecutorService executor = Executors.newFixedThreadPool(32)) {
            List<Replacement> tasks = new ArrayList<>();
            for (BypassRoute bypassRoute : bypassRoutes) {
                tasks.add(new Replacement(bypassRoute.website(), executor.submit(() -> replaceIp(bypassRoute, dnsResolver))));
            }
            for (Replacement replacement : tasks) {
                try {
                    replacement.task().get();
                } catch (ExecutionException exception) {
                    throw new ProfileSetupException("Failed to replace donor DNS IP for " + replacement.domain(),
                            exception.getCause());
                }
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ProfileSetupException("Donor DNS resolution was interrupted", exception);
        }
    }

    private static void replaceIp(BypassRoute bypassRoute, Resolver dnsResolver) {
        String donorIp = chooseIp(bypassRoute.ip(), fetchDonorIps(bypassRoute.website(), dnsResolver, true));
        if (!bypassRoute.ip().equals(donorIp)) {
            Log.common("Changed IP for %s: %s -> %s".formatted(bypassRoute.website(), bypassRoute.ip(), donorIp));
            bypassRoute.ip(donorIp);
        }
    }

    private record Replacement(String domain, Future<?> task) {}

    static String chooseIp(String currentIp, SequencedSet<String> donorIps) {
        return donorIps.isEmpty() || donorIps.contains(currentIp) ? currentIp : donorIps.getFirst();
    }

    public static List<BypassRoute> resolveGoogleAiCandidates(List<String> domains, String doh) {
        Resolver resolver = getDnsResolver(doh, "CLOUDFLARE_GOOGLE_AI_IP_SOURCE", false);
        resolver.setTimeout(Duration.ofSeconds(5));
        return resolveGoogleAiCandidates(domains, resolver);
    }

    static List<BypassRoute> resolveGoogleAiCandidates(List<String> domains, Resolver resolver) {
        List<BypassRoute> candidates = new ArrayList<>();
        for (String domain : domains) {
            List<String> ips = fetchDonorIps(domain, resolver, false).stream()
                    .filter(DonorDnsUtils::isPublicAddress)
                    .sorted()
                    .toList();
            if (ips.isEmpty()) {
                Log.warning("Selected Google AI DoH source returned no public IPv4 addresses for " + domain);
                return List.of();
            }
            Log.common("Selected Google AI DoH source returned %s candidates for %s".formatted(ips.size(), domain));
            for (String ip : ips) candidates.add(new BypassRoute(ip, domain));
        }
        return List.copyOf(candidates);
    }

    private static boolean isPublicAddress(String ip) {
        try {
            NetworkTargetPolicy.requirePublicAddress(InetAddress.ofLiteral(ip));
            return true;
        } catch (IOException exception) {
            return false;
        }
    }

    private static Resolver getDnsResolver(String dns, String setting, boolean allowPlainDns) {
        try {
            if (dns.startsWith("https://")) {
                URI uri = URI.create(dns);
                NetworkTargetPolicy.requirePublicHttps(uri);
                return new DohResolver(dns);
            }
            if (allowPlainDns && Address.isDottedQuad(dns)) {
                NetworkTargetPolicy.requirePublicAddress(InetAddress.getByName(dns));
                return new SimpleResolver(dns);
            }
            throw new UnknownHostException();
        } catch (IOException | IllegalArgumentException exception) {
            throw UserInputException.noStackTrace(
                    allowPlainDns
                            ? "Invalid " + setting + " value. Use a public IPv4 address or public HTTPS DoH endpoint."
                            : "Invalid " + setting + " value. Use hosts, a donor preset, or a public HTTPS DoH endpoint."
            );
        }
    }

    private static SequencedSet<String> fetchDonorIps(String domain, Resolver resolver, boolean useSharedCache) {
        try {
            Lookup lookup = new Lookup(domain, Type.A);
            lookup.setResolver(resolver);
            if (!useSharedCache) lookup.setCache(null);
            Record[] records = lookup.run();
            if (records == null) return new LinkedHashSet<>();
            return Arrays.stream(records).filter(ARecord.class::isInstance)
                    .map(record -> ((ARecord) record).getAddress().getHostAddress())
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        } catch (TextParseException exception) {
            Log.fail("Invalid domain address: " + domain);
            return new LinkedHashSet<>();
        }
    }
}
