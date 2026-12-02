package com.novibe;


import com.novibe.common.DnsTaskRunner;
import com.novibe.common.base_structures.DnsProfile;
import com.novibe.common.config.AppSettings;
import com.novibe.common.exception.ProfileFailureException;
import com.novibe.common.exception.ProfileSetupException;
import com.novibe.common.exception.UserInputException;
import com.novibe.common.util.EnvParser;
import com.novibe.common.util.Log;
import com.novibe.common.util.ProfileFailuresCollector;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.util.List;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

import static java.util.Objects.nonNull;

public class App {

    public static void main(String[] args) {
        final AppSettings settings = AppSettings.fromEnvironment();
        final List<DnsProfile> dnsProfiles = EnvParser.parseProfiles(settings);
        final AnnotationConfigApplicationContext commonContext = loadCommonApplicationContext(settings);
        ProfileFailuresCollector failures = new ProfileFailuresCollector();

        for (DnsProfile dnsProfile : dnsProfiles) {
            AnnotationConfigApplicationContext currentContext = null;
            try {
                currentContext = loadCurrentProfileContext(dnsProfile, commonContext);

                DnsTaskRunner<?> runner = currentContext.getBean(DnsTaskRunner.class);
                runner.run();

            } catch (Exception exception) {
                ProfileSetupException failure = profileSetupCause(exception);
                if (failure == null) failure = new ProfileSetupException(exception.getMessage(), exception);
                Log.fail("Profile " + dnsProfile.number() + ": " + failure.getMessage());
                failures.add(dnsProfile, failure);
            } finally {
                if (nonNull(currentContext)) currentContext.close();
            }
        }
        commonContext.close();
        if (!failures.isEmpty()) {
            throw ProfileFailureException.noStackTrace(failures.summary(dnsProfiles.size()));
        }
    }

    static @Nullable ProfileSetupException profileSetupCause(Throwable thrown) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = thrown; current != null && seen.add(current); current = current.getCause()) {
            if (current instanceof ProfileSetupException failure) return failure;
        }
        return null;
    }

    private static AnnotationConfigApplicationContext loadCommonApplicationContext(AppSettings settings) {
        String commonsBasePackage = "com.novibe.common";
        AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
        context.registerBean(AppSettings.class, () -> settings);
        context.scan(commonsBasePackage);
        context.refresh();
        return context;
    }

    private static @NonNull AnnotationConfigApplicationContext loadCurrentProfileContext(DnsProfile dnsProfile, ApplicationContext commonContext) {
        String dnsBasePackage = switch (dnsProfile.dnsProvider()) {
            case "CLOUDFLARE" -> "com.novibe.dns.cloudflare";
            case "NEXTDNS" -> "com.novibe.dns.next_dns";
            default ->
                    throw UserInputException.noStackTrace("Unsupported DNS provider! Must be CLOUDFLARE or NEXTDNS. Was: " + dnsProfile.dnsProvider());
        };
        AnnotationConfigApplicationContext currentContext = new AnnotationConfigApplicationContext();
        currentContext.setParent(commonContext);
        currentContext.scan(dnsBasePackage);
        currentContext.registerBean(DnsProfile.class, () -> dnsProfile);
        currentContext.refresh();
        return currentContext;
    }

}
