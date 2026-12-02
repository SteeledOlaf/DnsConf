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
        Resolver dnsResolver = getDnsResolver(dnsProfile);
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
        String donorIp = chooseIp(bypassRoute.ip(), fetchDonorIps(bypassRoute.website(), dnsResolver));
        if (!bypassRoute.ip().equals(donorIp)) {
            Log.common("Changed IP for %s: %s -> %s".formatted(bypassRoute.website(), bypassRoute.ip(), donorIp));
            bypassRoute.ip(donorIp);
        }
    }

    private record Replacement(String domain, Future<?> task) {}

    static String chooseIp(String currentIp, SequencedSet<String> donorIps) {
        return donorIps.isEmpty() || donorIps.contains(currentIp) ? currentIp : donorIps.getFirst();
    }

    private static Resolver getDnsResolver(DnsProfile dnsProfile) {
        String dns = dnsProfile.donorDns();
        try {
            if (dns.startsWith("https://")) {
                URI uri = URI.create(dns);
                NetworkTargetPolicy.requirePublicHttps(uri);
                return new DohResolver(dns);
            }
            if (Address.isDottedQuad(dns)) {
                NetworkTargetPolicy.requirePublicAddress(InetAddress.getByName(dns));
                return new SimpleResolver(dns);
            }
            throw new UnknownHostException();
        } catch (IOException | IllegalArgumentException exception) {
            throw UserInputException.noStackTrace(
                    "Invalid DONOR_DNS value. Use a public IPv4 address or public HTTPS DoH endpoint."
            );
        }
    }

    private static SequencedSet<String> fetchDonorIps(String domain, Resolver resolver) {
        try {
            Lookup lookup = new Lookup(domain, Type.A);
            lookup.setResolver(resolver);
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
