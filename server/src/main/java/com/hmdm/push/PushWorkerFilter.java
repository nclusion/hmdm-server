package com.hmdm.push;

import com.fasterxml.jackson.databind.JsonNode;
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
    private static final Pattern BEARER = Pattern.compile("(?i)(?:^|,)\\s*Bearer[ \\t]+(.+)$");
    private static final String AUTH = "Authorization";
    private final WorkerPolicy policy;
    private final WorkerToken verifier;
    private final PushWorkerAccessMapper access;

    @Inject
    public PushWorkerFilter(WorkerPolicy policy, PushWorkerAccessMapper access) {
        this(policy, new WorkerToken(Clock.systemUTC(),
                new GoogleSigningKeys(Clock.systemUTC(), GoogleSigningKeys::fetch)::get), access);
    }

    public PushWorkerFilter(WorkerPolicy policy, WorkerToken verifier, PushWorkerAccessMapper access) {
        this.policy = policy;
        this.verifier = verifier;
        this.access = access;
    }

    @Override public void init(FilterConfig config) {}
    @Override public void destroy() {}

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

    // Only opaque input and the native HMDM token format can continue to session authentication.
    private static String workerBearer(HttpServletRequest request) {
        Enumeration<String> headers = request.getHeaders(AUTH);
        if (headers == null || !headers.hasMoreElements()) return null;
        String header = headers.nextElement().trim();
        if (headers.hasMoreElements()) return "";
        Matcher bearer = BEARER.matcher(header);
        if (!bearer.find()) return null;
        if (bearer.start() != 0 || header.contains(",")) return "";
        String token = bearer.group(1);
        int dot = token.indexOf('.');
        try {
            String first = dot < 0 ? token : token.substring(0, dot);
            JsonNode jose = WorkerToken.JSON.readTree(Base64.getUrlDecoder().decode(first));
            if ("HS512".equals(jose.path("alg").textValue()) && !jose.has("kid") && dot > 0) {
                int end = token.lastIndexOf('.');
                if (end > dot) {
                    JsonNode claims = WorkerToken.JSON.readTree(Base64.getUrlDecoder().decode(token.substring(dot + 1, end)));
                    if (claims.has("token") && !claims.has("iss") && !claims.has("aud")) return null;
                }
            }
            return token;
        } catch (IOException | RuntimeException ignored) {
            return dot < 0 ? null : token;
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
