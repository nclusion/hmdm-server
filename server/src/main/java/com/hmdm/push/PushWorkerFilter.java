package com.hmdm.push;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;
import com.hmdm.notification.PushLog;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.domain.UserRole;
import com.hmdm.persistence.domain.UserRolePermission;
import com.hmdm.persistence.mapper.PushWorkerAccessMapper;
import com.hmdm.security.SecurityContext;

import javax.inject.Inject;
import javax.inject.Singleton;
import javax.servlet.*;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletRequestWrapper;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Clock;
import java.util.Base64;
import java.util.Collections;
import java.util.Enumeration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Singleton
public final class PushWorkerFilter implements Filter {
    private static final Pattern BEARER = Pattern.compile("(?i)(?:^|,)\\s*Bearer[ \\t]+([^,]+)");
    // Duplicate header fields must reach strict verification, never the session fallback.
    private static final ObjectReader HEADER = WorkerToken.JSON.copy()
            .disable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).reader();
    private static final String AUTH = "Authorization";
    private final WorkerPolicy policy;
    private final WorkerToken verifier;
    private final GoogleSigningKeys signingKeys;
    private final PushWorkerAccessMapper access;

    @Inject
    public PushWorkerFilter(WorkerPolicy policy, PushWorkerAccessMapper access) {
        this(policy, access, new GoogleSigningKeys(Clock.systemUTC(), GoogleSigningKeys::fetch));
    }

    PushWorkerFilter(WorkerPolicy policy, PushWorkerAccessMapper access, GoogleSigningKeys signingKeys) {
        this(policy, new WorkerToken(Clock.systemUTC(), signingKeys::get), access, signingKeys);
    }

    public PushWorkerFilter(WorkerPolicy policy, WorkerToken verifier, PushWorkerAccessMapper access) {
        this(policy, verifier, access, null);
    }

    private PushWorkerFilter(WorkerPolicy policy, WorkerToken verifier, PushWorkerAccessMapper access,
                             GoogleSigningKeys signingKeys) {
        this.signingKeys = signingKeys;
        this.policy = policy;
        this.verifier = verifier;
        this.access = access;
    }

    @Override public void init(FilterConfig config) {}
    @Override public void destroy() {
        if (signingKeys != null) signingKeys.shutdown();
    }

    @Override
    public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain) throws IOException, ServletException {
        HttpServletRequest request = (HttpServletRequest) req;
        HttpServletResponse response = (HttpServletResponse) res;
        boolean push = (request.getContextPath() + "/rest/private/push").equals(request.getRequestURI());
        String token = workerBearer(request);
        if (token == null) {
            try {
                chain.doFilter(req, res);
            } catch (com.hmdm.security.SecurityException failure) {
                if (!push) throw failure;
                throw PushLog.failure(null, PushLog.Stage.API, null, PushLog.Code.FORBIDDEN);
            }
            return;
        }
        if (!push || !"POST".equals(request.getMethod())) {
            PushLog.rejected(PushLog.Code.FORBIDDEN);
            response.setStatus(403);
            return;
        }
        if (!policy.authenticates(verifier, token)) {
            PushLog.rejected(PushLog.Code.INVALID_TOKEN);
            response.setStatus(401);
            return;
        }
        if (!enabled()) {
            response.setStatus(403);
            return;
        }

        SecurityContext.init(new Worker(policy));
        try {
            chain.doFilter(new HttpServletRequestWrapper(request) {
                @Override public String getHeader(String name) {
                    return AUTH.equalsIgnoreCase(name) ? null : super.getHeader(name);
                }
                @Override public Enumeration<String> getHeaders(String name) {
                    return AUTH.equalsIgnoreCase(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
                }
            }, res);
        } finally {
            SecurityContext.release();
        }
    }

    private boolean enabled() {
        try {
            Boolean enabled = access.enabled();
            if (Boolean.TRUE.equals(enabled)) return true;
            PushLog.rejected(enabled == null ? PushLog.Code.UNAVAILABLE : PushLog.Code.WORKER_DISABLED);
            return false;
        } catch (RuntimeException ignored) {
            PushLog.rejected(PushLog.Code.UNAVAILABLE);
            return false;
        }
    }

    private static String workerBearer(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders(AUTH);
        boolean first = true;
        while (headers != null && headers.hasMoreElements()) {
            String header = headers.nextElement().trim();
            Matcher bearer = BEARER.matcher(header);
            while (bearer.find()) {
                String token = bearer.group(1).trim();
                boolean oversized = token.length() > WorkerToken.MAX_LENGTH;
                if (!workerCandidate(token, oversized)) continue;
                if (oversized || !first || headers.hasMoreElements() || header.contains(",")) return "";
                return token;
            }
            first = false;
        }
        return null;
    }

    // For oversized input inspect only the shape and header, never the claims or signature.
    private static boolean workerCandidate(String token, boolean oversized) {
        int dot = token.indexOf('.');
        int end = token.indexOf('.', dot + 1);
        if (dot < 1 || end <= dot + 1 || end == token.length() - 1 || token.indexOf('.', end + 1) >= 0) {
            return false;
        }
        JsonNode header;
        try {
            header = HEADER.readTree(Base64.getUrlDecoder().decode(token.substring(0, dot)));
        } catch (IOException | IllegalArgumentException ignored) {
            return false;
        }
        if (header == null || !header.isObject()) return false;
        if (oversized || !"HS512".equals(header.path("alg").textValue()) || header.has("kid")) return true;
        try {
            JsonNode claims = WorkerToken.JSON.readTree(Base64.getUrlDecoder().decode(token.substring(dot + 1, end)));
            return !claims.has("token") || claims.has("iss") || claims.has("aud");
        } catch (IOException | IllegalArgumentException ignored) {
            return true;
        }
    }

    public static boolean isAuthenticatedWorker() {
        return currentPolicy() != null;
    }

    static WorkerPolicy currentPolicy() {
        SecurityContext context = SecurityContext.get();
        User user = context == null ? null : context.getCurrentUser().orElse(null);
        return user instanceof Worker ? ((Worker) user).policy : null;
    }

    private static final class Worker extends User {
        private final WorkerPolicy policy;

        @Override public String toString() {
            return "Worker";
        }

        Worker(WorkerPolicy policy) {
            this.policy = policy;
            setCustomerId(policy.customer);
            setLogin("push-worker");
            UserRolePermission push = new UserRolePermission();
            push.setName("push_api");
            UserRole role = new UserRole();
            role.setPermissions(Collections.singletonList(push));
            setUserRole(role);
        }
    }
}
