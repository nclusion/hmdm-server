package com.hmdm.push;

import java.util.HashSet;
import java.util.Set;
import java.util.function.Function;

public final class WorkerPolicy {
    private final String audience;
    private final String subject;
    private final Set<String> packages = new HashSet<>();
    final int customer;

    public WorkerPolicy(Function<String, String> settings) {
        audience = settings.apply("push.worker.audience");
        subject = settings.apply("push.worker.subject");
        customer = customerId(settings.apply("push.worker.customer.id"));
        String environment = settings.apply("push.worker.environment");
        String approved = settings.apply("push.worker.packages");
        if (approved == null || !("dev".equals(environment) || "prod".equals(environment))) return;
        for (String item : approved.split(",")) {
            String pkg = item.trim();
            if ("com.nclusion.pushtest.dev".equals(pkg) && !"dev".equals(environment)) continue;
            if (pkg.matches("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")) packages.add(pkg);
        }
    }

    private static int customerId(String id) {
        try {
            return Integer.parseInt(id);
        } catch (NumberFormatException ignored) {
            return 0;
        }
    }

    boolean authenticates(WorkerToken verifier, String token) {
        return customer > 0 && !packages.isEmpty() && audience != null && !audience.trim().isEmpty()
                && subject != null && !subject.trim().isEmpty() && verifier.valid(token, audience, subject);
    }

    boolean approves(String pkg) {
        return packages.contains(pkg);
    }
}
