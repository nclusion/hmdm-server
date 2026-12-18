package com.hmdm.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.inject.Binding;
import com.google.inject.Guice;
import com.google.inject.Module;
import com.hmdm.guice.Initializer;
import com.google.inject.servlet.*;
import com.google.inject.spi.DefaultBindingTargetVisitor;
import com.google.inject.spi.Element;
import com.google.inject.spi.Elements;
import com.hmdm.notification.persistence.domain.PushMessage;
import com.hmdm.persistence.DeviceDAO;
import com.hmdm.persistence.GroupDAO;
import com.hmdm.persistence.UserDAO;
import com.hmdm.persistence.domain.Device;
import com.hmdm.persistence.domain.DeviceSearchRequest;
import com.hmdm.persistence.domain.Group;
import com.hmdm.persistence.domain.User;
import com.hmdm.persistence.mapper.DeviceMapper;
import com.hmdm.persistence.mapper.PushWorkerAccessMapper;
import com.hmdm.persistence.mapper.UserMapper;
import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.rest.PluginAccessFilter;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.rest.filter.AuditFilter;
import com.hmdm.push.PushWorkerFilter;
import com.hmdm.push.WorkerPolicy;
import com.hmdm.push.WorkerToken;
import com.hmdm.rest.filter.*;
import com.hmdm.rest.json.PaginatedData;
import com.hmdm.rest.resource.PushApiResource;
import com.hmdm.rest.resource.PushWorkerAccessResource;
import com.hmdm.security.SecurityContext;
import com.hmdm.security.jwt.JWTFilter;
import com.hmdm.security.jwt.TokenProvider;

import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.WriterAppender;
import org.glassfish.jersey.internal.MapPropertiesDelegate;
import org.glassfish.jersey.jackson.JacksonFeature;
import org.glassfish.jersey.server.ApplicationHandler;
import org.glassfish.jersey.server.ContainerRequest;
import org.glassfish.jersey.server.ResourceConfig;
import org.junit.Test;

import javax.servlet.Filter;
import javax.servlet.ServletContext;
import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpSession;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static com.hmdm.push.WorkerTokenTest.*;
import static org.junit.Assert.*;

public class PushWorkerFilterTest extends PushLogCapture {
    private static final String PUSH = "/rest/private/push";
    private static final String APP = "com.nclusion.pushtest.dev";
    private final TokenProvider nativeTokens = new TokenProvider();
    private final User admin = operator();
    private User sessionUser = admin;
    private User databaseUser = admin;
    private boolean enabled = true;
    private boolean unavailable;
    private boolean failSend;
    private PushTestClock lookupClock;
    private boolean missingRow;
    private String additionalHeader;
    private int lookups;
    private final PushWorkerAccessMapper access = new PushWorkerAccessMapper() {
        public Boolean enabled() {
            if (unavailable) throw new IllegalStateException(CONTENT);
            return missingRow ? null : enabled;
        }
        public int setEnabled(boolean value) {
            if (unavailable) throw new IllegalStateException(CONTENT);
            if (missingRow) return 0;
            enabled = value;
            return 1;
        }
    };
    private final Map<String, String> config = new HashMap<>();
    private final WorkerToken verifier = new WorkerToken(CLOCK, id -> "synthetic-key".equals(id) ? KEY.getPublic() : null);
    private boolean baseline;
    private String allowed = "";
    private int status;
    private boolean cors;

    public PushWorkerFilterTest() {
        config.put("push.worker.environment", "dev");
        config.put("push.worker.audience", AUDIENCE);
        config.put("push.worker.subject", SUBJECT);
        config.put("push.worker.customer.id", "123456");
        config.put("push.worker.packages", APP);
    }

    private static User operator() {
        asAdmin();
        User user = SecurityContext.get().getCurrentUser().get();
        user.setAuthToken("synthetic-session");
        SecurityContext.release();
        return user;
    }

    @Test
    public void authenticatesOnlyTheExactOperationAndReleasesThePrincipal() throws Exception {
        String token = sign(claims());
        assertEquals(204, request("POST", PUSH, token, (req, res) -> {
            assertTrue(PushWorkerFilter.isAuthenticatedWorker());
            User worker = SecurityContext.get().getCurrentUser().get();
            assertFalse(worker.toString().contains(worker.getLogin()));
            assertEquals("Worker", worker.toString());
            assertFalse(SecurityContext.get().isSuperAdmin());
            assertTrue(SecurityContext.get().hasPermission("push_api"));
            assertFalse(SecurityContext.get().hasPermission("settings"));
            assertEquals(123456, (int) SecurityContext.get().getCurrentCustomerId().get());
            HttpServletRequest http = (HttpServletRequest) req;
            assertTrue(http.getHeader("Authorization") == null);
            assertFalse(http.getHeaders("authorization").hasMoreElements());
            ((HttpServletResponse) res).setStatus(204);
        }));
        assertTrue(cors);
        for (String path : Arrays.asList("/rest/private/devices", "/rest/notification/private/poll",
                "/rest/plugins/audit/private/search", "/rest/plugin/main/private/list", "/rest/plugins/push/private/send",
                "/rest/public/jwt/login", "/api/private/push", "/rest/private/push-worker/restore",
                PUSH + "/", "/rest/private//push", "/rest/private/%70ush", "/rest/private/Push")) {
            assertEquals(403, request("POST", path, token, (req, res) -> fail()));
        }
        for (String method : Arrays.asList("HEAD", "GET", "PUT", "OPTIONS", "DELETE")) {
            assertEquals(403, request(method, PUSH, token, (req, res) -> fail()));
        }
        assertEquals(400, request("POST", PUSH + ";jsessionid=synthetic", token, (req, res) -> fail()));
        assertEquals(0, lookups);
        allowed = "192.0.2.1";
        assertEquals(403, request("POST", PUSH, token, (req, res) -> fail()));
    }

    // Traverse the production URL bindings in installation order with real filters and local persistence.
    private static class Filters extends DefaultBindingTargetVisitor<Object, LinkedFilterBinding>
            implements ServletModuleTargetVisitor<Object, LinkedFilterBinding> {
        public LinkedFilterBinding visit(LinkedFilterBinding filter) { return filter; }
        public LinkedFilterBinding visit(InstanceFilterBinding filter) { return null; }
        public LinkedFilterBinding visit(LinkedServletBinding servlet) { return null; }
        public LinkedFilterBinding visit(InstanceServletBinding servlet) { return null; }
    }

    private static final List<Element> MODULES = servletBindings();

    // Read the actual startup list, including discovered plugins, without starting the database or background tasks.
    private static List<Element> servletBindings() {
        try {
            Initializer initializer = new Initializer();
            Field context = Initializer.class.getDeclaredField("context");
            context.setAccessible(true);
            context.set(initializer, proxy(ServletContext.class, (self, call, args) -> null));
            Method modules = Initializer.class.getDeclaredMethod("getModules");
            modules.setAccessible(true);
            List<Module> servlets = new ArrayList<>();
            for (Object module : (List<?>) modules.invoke(initializer)) {
                if (module instanceof ServletModule) servlets.add((ServletModule) module);
            }
            return Elements.getElements(servlets);
        } catch (ReflectiveOperationException failure) {
            throw new AssertionError(failure);
        }
    }

    private int request(String method, String path, String token, FilterChain endpoint) throws Exception {
        status = 200;
        cors = false;
        HttpSession session = proxy(HttpSession.class, (self, call, args) ->
                "getAttribute".equals(call.getName()) && "credentials".equals(args[0]) ? sessionUser : null);
        HttpServletRequest request = proxy(HttpServletRequest.class, (self, call, args) -> {
            switch (call.getName()) {
                case "getMethod": return method;
                case "getRequestURI": return "/test" + path;
                case "getContextPath": return "/test";
                case "getServletPath": return path;
                case "getSession": return session;
                case "getRemoteAddr": return "192.0.2.10";
                case "getLocalAddr": return "192.0.2.11";
                case "getHeader": return token == null ? null : "Bearer " + token;
                case "getHeaders":
                    List<String> headers = new ArrayList<>();
                    if (token != null) headers.add("Bearer " + token);
                    if (additionalHeader != null) headers.add(additionalHeader);
                    return Collections.enumeration(headers);
                default: return null;
            }
        });
        HttpServletResponse response = proxy(HttpServletResponse.class, (self, call, args) -> {
            if ("setStatus".equals(call.getName()) || "sendError".equals(call.getName())) status = (int) args[0];
            if ("addHeader".equals(call.getName()) && "Access-Control-Allow-Origin".equals(args[0])) cors = true;
            return null;
        });
        PluginMapper plugins = proxy(PluginMapper.class, (self, call, args) -> Collections.emptyList());
        PluginStatusCache cache = new PluginStatusCache(plugins) {
            @Override public boolean isPluginDisabled(String id) { return false; }
        };
        UserMapper users = proxy(UserMapper.class, (self, call, args) -> {
            lookups++;
            return databaseUser;
        });
        Map<Class<?>, Filter> filters = new HashMap<>();
        filters.put(ApiOriginFilter.class, new ApiOriginFilter());
        filters.put(HstsFilter.class, new HstsFilter());
        filters.put(PublicIPFilter.class, new PublicIPFilter());
        filters.put(PushWorkerFilter.class, new PushWorkerFilter(new WorkerPolicy(config::get), verifier, access));
        filters.put(JWTFilter.class, new JWTFilter(nativeTokens, new Devices() {
            @Override public User findByLoginOrEmail(String login) {
                lookups++;
                return databaseUser;
            }
        }));
        filters.put(AuthFilter.class, new AuthFilter(new UserDAO(users, 1)));
        filters.put(PrivateIPFilter.class, new PrivateIPFilter(allowed, "", ""));
        filters.put(AuditFilter.class, new AuditFilter(null, null, cache, "", ""));
        filters.put(PluginAccessFilter.class, new PluginAccessFilter(cache));
        FilterChain chain = endpoint;
        for (int i = MODULES.size() - 1; i >= 0; i--) {
            Element element = MODULES.get(i);
            if (!(element instanceof Binding)) continue;
            LinkedFilterBinding binding = ((Binding<?>) element).acceptTargetVisitor(new Filters());
            if (binding == null || !binding.matchesUri(path)) continue;
            Class<?> type = binding.getLinkedKey().getTypeLiteral().getRawType();
            if (baseline && type == PushWorkerFilter.class) continue;
            Filter filter = filters.get(type);
            assertNotNull(type.getName(), filter);
            FilterChain next = chain;
            chain = (req, res) -> filter.doFilter(req, res, next);
        }
        new PathParameterFilter().doFilter(request, response, chain);
        assertNull(SecurityContext.get());
        return status;
    }

    @Test
    public void neverUsesAnAdministratorSessionForRejectedWorkerTokens() throws Exception {
        String valid = sign(claims());
        String altered = sign("{\"alg\":\"HS512\"}", claims().toString(), KEY);
        for (String invalid : Arrays.asList(sign(claims().put("aud", "synthetic-other")),
                sign(claims().put("sub", "synthetic-other")), sign(claims().put("exp", NOW)),
                sign(claims().put("iss", "synthetic-other")), altered,
                sign("{\"alg\":\"none\",\"alg\":\"RS256\",\"kid\":\"synthetic-key\"}", claims().toString(), KEY),
                valid.substring(0, valid.lastIndexOf('.') + 1) + "broken")) {
            assertEquals(401, request("POST", PUSH, invalid, (req, res) -> fail()));
        }
        for (String name : new ArrayList<>(config.keySet())) {
            String value = config.remove(name);
            assertEquals(401, request("POST", PUSH, valid, (req, res) -> fail()));
            config.put(name, value);
        }
        expect(Level.INFO, "stage=AUTH transport=HTTP outcome=REJECTED errorCode=INVALID_TOKEN");
        unavailable = true;
        assertEquals(403, request("POST", PUSH, valid, (req, res) -> fail()));
        expect(Level.INFO, "stage=AUTH transport=HTTP outcome=REJECTED errorCode=UNAVAILABLE");
        assertEquals(0, lookups);
    }

    @Test
    public void nativeAndSessionLoginsRetainTheirResultsOnPrivateRoutes() throws Exception {
        String nativeToken = nativeTokens.createToken(admin, false);
        for (boolean base : new boolean[]{true, false}) {
            baseline = base;
            for (String path : Arrays.asList(PUSH, "/rest/private/devices", "/rest/notification/private/poll",
                    "/rest/plugin/main/private/list", "/rest/plugins/audit/private/search")) {
                for (String token : Arrays.asList(null, "", "synthetic-junk", nativeToken)) {
                    sessionUser = admin;
                    assertEquals(204, request("GET", path, token, (req, res) -> {
                        assertFalse(PushWorkerFilter.isAuthenticatedWorker());
                        assertTrue(SecurityContext.get().isSuperAdmin());
                        ((HttpServletResponse) res).setStatus(204);
                    }));
                    assertTrue(cors);
                }
                sessionUser = null;
                assertEquals(403, request("GET", path, null, (req, res) -> fail()));
            }
            assertEquals(204, request("POST", PUSH, nativeToken, (req, res) ->
                    ((HttpServletResponse) res).setStatus(204)));
        }
    }

    @Test
    public void sanitizesOnlyThePushSessionFailureAndPreservesContainerFailure() {
        databaseUser = operator();
        databaseUser.setCustomerId(654321);
        baseline = true;
        assertThrows(com.hmdm.security.SecurityException.class, () -> request("POST", PUSH, null, (a, b) -> fail()));
        baseline = false;
        RuntimeException failure = assertThrows(PushLog.Failure.class,
                () -> request("POST", PUSH, null, (a, b) -> fail()));
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("synthetic"));
        assertFalse(failure.toString().contains("654321"));
        assertFalse(failure.toString().contains("456789"));
        assertThrows(com.hmdm.security.SecurityException.class,
                () -> request("POST", "/rest/private/devices", null, (a, b) -> fail()));
        assertNull(SecurityContext.get());
    }

    private final List<PushMessage> sent = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private ApplicationHandler handler;
    private String result;

    private ApplicationHandler application() {
        DeviceMapper mapper = proxy(DeviceMapper.class, (self, call, args) -> {
            if (!"getDeviceByNumber".equals(call.getName())) throw new AssertionError();
            if (lookupClock != null) lookupClock.atDeadline();
            if ("synthetic-failure".equals(args[0])) throw new IllegalArgumentException(CONTENT);
            Device device = device();
            if ("synthetic-other".equals(args[0])) {
                device.setCustomerId(654321);
                return device;
            }
            device.setCustomerId(123456);
            return DEVICE.equals(args[0]) ? device : null;
        });
        DeviceDAO devices = new DeviceDAO(mapper, null, Guice.createInjector(), null, 0) {
            @Override public PaginatedData<Device> getAllDevices(DeviceSearchRequest request) {
                return new PaginatedData<>(Collections.singletonList(device()), 1);
            }
        };
        PushService service = new PushService(null, null, null, null) {
            @Override public int send(PushMessage message) {
                if (failSend) throw new IllegalStateException(CONTENT);
                sent.add(message);
                return 1;
            }
        };
        GroupDAO groups = new GroupDAO(null) {
            @Override public Group getGroupByName(String name) {
                Group group = new Group();
                group.setId(1);
                return group;
            }
        };
        PushExpiry expiry = new PushExpiry(lookupClock == null ? CLOCK : lookupClock);
        ResourceConfig resources = new ResourceConfig()
                .registerInstances(new PushApiResource(service, devices, groups, expiry))
                .register(JacksonFeature.class);
        resources.packages("com.hmdm.push").registerInstances(new PushWorkerAccessResource(access));
        return new ApplicationHandler(resources);
    }

    private int http(String method, String path, String token, String body) throws Exception {
        if (handler == null) handler = application();
        result = "";
        return request(method, path, token, (req, res) -> {
            ContainerRequest jersey = new ContainerRequest(URI.create("http://localhost/rest/"),
                    URI.create("http://localhost" + path), method, null, new MapPropertiesDelegate());
            jersey.header("Content-Type", "application/json");
            jersey.setEntityStream(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try {
                int code = handler.apply(jersey, output).get().getStatus();
                result = output.toString("UTF-8");
                ((HttpServletResponse) res).setStatus(code);
            } catch (Exception ignored) {
                throw new AssertionError("Unexpected resource failure");
            }
        });
    }

    private ObjectNode body(String pkg) {
        ObjectNode body = json.createObjectNode().put("correlationId", ID).put("messageType", "broadcast")
                .put("payload", "{\"pkg\":\"" + pkg + "\",\"extra\":{\"count\":1,\"ok\":true}}");
        body.put("deadline", CLOCK.instant().plusSeconds(60).toString());
        body.putArray("deviceNumbers").add(DEVICE);
        return body;
    }

    @Test
    public void workerRequiresAValidUtcDeadline() throws Exception {
        String token = sign(claims());
        ObjectNode missing = body(APP);
        missing.remove("deadline");
        for (ObjectNode invalid : Arrays.asList(missing, body(APP).putNull("deadline"),
                body(APP).put("deadline", NOW), body(APP).put("deadline", CONTENT),
                body(APP).put("deadline", "2030-01-01T12:00:00+01:00"))) {
            assertEquals(400, http("POST", PUSH, token, invalid.toString()));
            assertEquals("", result);
        }
        assertTrue(sent.isEmpty());
        expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=INVALID_DEADLINE");
    }

    @Test
    public void expiredWorkerPushIsRejectedBeforeLookupOrSend() throws Exception {
        String token = sign(claims());
        for (long delta : new long[]{0, -1}) {
            ObjectNode expired = body(APP).put("deadline", CLOCK.instant().plusNanos(delta).toString());
            expired.putArray("deviceNumbers").add("synthetic-failure");
            assertEquals(400, http("POST", PUSH, token, expired.toString()));
            assertEquals("{\"errorCode\":\"EXPIRED\"}", result);
        }
        assertTrue(sent.isEmpty());
        expect(Level.WARN, ID + " stage=API transport=HTTP targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void expiredDuringLookupIsRejectedBeforeSubmission() throws Exception {
        lookupClock = new PushTestClock();
        ObjectNode request = body(APP).put("deadline", "1970-01-01T00:00:10Z");
        assertEquals(400, http("POST", PUSH, sign(claims()), request.toString()));
        assertEquals("{\"errorCode\":\"EXPIRED\"}", result);
        assertTrue(sent.isEmpty());
        expect(Level.WARN, ID + " stage=API transport=HTTP targetCount=1 outcome=SKIPPED errorCode=EXPIRED");
    }

    @Test
    public void onlyWorkerSendsCarryTheOriginalDeadline() throws Exception {
        String token = sign(claims());
        String payload = "{\"pkg\":\"" + APP + "\",\"extra\":{\"deadline\":\"synthetic\"}}";
        ObjectNode request = body(APP).put("deadline", CLOCK.instant().plusNanos(1).toString()).put("payload", payload);
        assertEquals(200, http("POST", PUSH, token, request.toString()));
        assertEquals(new java.math.BigDecimal("1800000000.000000001"), sent.get(0).getDeadline());
        assertEquals(payload, sent.get(0).getPayload());
        assertFalse(json.valueToTree(sent.get(0)).has("deadline"));
        request.put("worker", true).put("deadline", "2000-01-01T00:00:00Z");
        assertEquals(200, http("POST", PUSH, null, request.toString()));
        assertNull(sent.get(1).getDeadline());
        assertEquals(payload, sent.get(1).getPayload());
    }

    @Test
    public void superAdminCanCutOffAndRestoreAnIssuedToken() throws Exception {
        String token = sign(claims());
        String push = body(APP).toString();
        sessionUser = null;
        assertEquals(200, http("POST", PUSH, token, push));
        assertEquals("OK", json.readTree(result).path("status").asText());
        assertEquals(1, sent.size());
        assertEquals(ID, sent.get(0).getCorrelationId());
        assertEquals(987654, (int) sent.get(0).getDeviceId());
        assertEquals(body(APP).get("payload").asText(), sent.get(0).getPayload());
        expect(Level.INFO, ID + " stage=API transport=HTTP targetCount=1 outcome=SUBMITTED");
        String control = "/rest/private/push-worker/";
        assertEquals(403, http("PUT", control + "deny", null, ""));
        sessionUser = admin;
        assertEquals(204, http("PUT", control + "deny", null, ""));
        expectWorkerAccessEvents("DENIED");
        assertEquals(403, http("POST", PUSH, token, push));
        assertEquals(403, http("PUT", control + "restore", token, ""));
        admin.getUserRole().setSuperAdmin(false);
        assertEquals(403, http("PUT", control + "restore", null, ""));
        assertEquals(403, http("POST", PUSH, token, push));
        assertEquals(1, sent.size());
        admin.getUserRole().setSuperAdmin(true);
        assertEquals(204, http("PUT", control + "restore", null, ""));
        expectWorkerAccessEvents("DENIED", "RESTORED");
        assertEquals(200, http("POST", PUSH, token, push));
        assertEquals(2, sent.size());
    }

    @Test
    public void rejectsAmbiguousOrBroaderSendsBeforeDispatch() throws Exception {
        String token = sign(claims());
        ObjectNode missing = body(APP);
        missing.remove("deviceNumbers");
        String valid = body(APP).toString();
        for (String bad : Arrays.asList("[]", "null", "{}", "", CONTENT, missing.toString(),
                valid.replace("[\"" + DEVICE + "\"]", "[]"),
                valid.replace("[\"" + DEVICE + "\"]", "[12]"),
                valid.replace(DEVICE, ""), valid.replace(DEVICE, " "),
                valid.replace(DEVICE, DEVICE + "\",\"" + DEVICE),
                valid.replace(DEVICE, "synthetic-unknown"), valid.replace(DEVICE, "synthetic-other"),
                valid.replace("broadcast", "Broadcast"), valid.replace("broadcast", "other"),
                body(APP).put("broadcast", false).toString(), body(APP).put("broadcast", true).toString(),
                body(APP).put("groups", false).toString(), "{\"groups\":[]," + valid.substring(1),
                "{\"groups\":[\"synthetic-group\"]," + valid.substring(1),
                "{\"deviceNumbers\":[]," + valid.substring(1), valid + "{}",
                body(APP).putObject("payload").put("pkg", APP).toString())) {
            assertEquals(400, http("POST", PUSH, token, bad));
            assertEquals("", result);
        }
        expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=DEVICE_NOT_FOUND");
        expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=INVALID_TARGET");
        assertTrue(sent.isEmpty());
    }

    @Test
    public void validatesTheLauncherEnvelopeAndDevOnlyPackage() throws Exception {
        String token = sign(claims());
        String pkg = "\"pkg\":\"" + APP + "\"";
        for (String payload : Arrays.asList("null", "[]", "{}", "synthetic", "{\"pkg\":42}",
                "{\"pkg\":[\"" + APP + "\"]}", "{\"pkg\":\"" + APP + " \"}", "{\"pkg\":\"" + APP + ".other\"}",
                "{\"PKG\":\"" + APP + "\"}", "{\"pkg\":\"" + APP.toUpperCase(Locale.ROOT) + "\"}",
                "{" + pkg + "}{}", "{\"pkg\":\"other\"," + pkg + "}", "{" + pkg + ",\"p\\u006bg\":\"other\"}",
                "{" + pkg + ",\"Pkg\":\"other\"}", "{" + pkg + ",\"pkg \":\"other\"}",
                "{" + pkg + ",\"action\":\"synthetic\"}", "{" + pkg + ",\"action\":null}",
                "{" + pkg + ",\"extra\":[]}", "{" + pkg + ",\"extra\":null}",
                "{" + pkg + ",\"extra\":{\"x\":null}}", "{" + pkg + ",\"extra\":{\"x\":{}}}",
                "{" + pkg + ",\"extra\":{\"x\":[1]}}")) {
            assertEquals(400, http("POST", PUSH, token, body(APP).put("payload", payload).toString()));
            assertEquals("", result);
        }
        assertTrue(sent.isEmpty());
        String payload = "{" + pkg + ",\"action\":\"com.nclusion.launcher.action.APP_PUSH\","
                + "\"extra\":{\"x\":1.5,\"body\":\"synthetic\",\"ok\":true},\"future\":{}}";
        assertEquals(200, http("POST", PUSH, token, body(APP).put("payload", payload).toString()));
        config.put("push.worker.environment", "prod");
        config.put("push.worker.packages", APP + ", synthetic.approved");
        assertEquals(400, http("POST", PUSH, token, body(APP).toString()));
        assertEquals(200, http("POST", PUSH, token, body("synthetic.approved").toString()));
        assertEquals(2, sent.size());
    }

    private static String segment(String value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    public void administrativeDeliveryAndHttpResponsesMatchTheOriginalChain() throws Exception {
        // Fixed expectations from the parent resource, independent of the implementation under test.
        String nativeToken = nativeTokens.createToken(admin, false);
        String object = segment("{}");
        String compact = object + "." + object + ".synthetic";
        for (String token : Arrays.asList(null, nativeToken, "", "synthetic-junk", segment("123"),
                segment("\"synthetic\""), object, object + "." + object, segment("123") + ".x.y",
                segment("{\"alg\":\"RS256\"}") + ".x", "broken!.x.y", object + ".x.y.z", compact)) {
            boolean restricted = compact.equals(token);
            sessionUser = nativeToken.equals(token) ? null : admin;
            String draft = body("synthetic.unapproved").put("messageType", "synthetic-type")
                    .put("worker", true).toString();
            String[] bodies = {draft, draft.replace(DEVICE, "synthetic-unknown"), draft.replace(DEVICE, DEVICE + "\",\"" + DEVICE),
                    "{\"groups\":[\"synthetic\"]," + draft.substring(1), "{\"broadcast\":true," + draft.substring(1)};
            int[] counts = {1, 0, 2, 2, 1};
            for (int i = 0; i < bodies.length; i++) {
                sent.clear();
                assertEquals(restricted ? 401 : 200, http("POST", PUSH, token, bodies[i]));
                assertTrue(cors);
                assertEquals(restricted ? "" : "{\"status\":\"OK\",\"message\":null,\"data\":null}", result);
                assertEquals(restricted ? 0 : counts[i], sent.size());
                for (PushMessage message : sent) {
                    assertEquals(987654, (int) message.getDeviceId());
                    assertEquals(body("synthetic.unapproved").path("payload").textValue(), message.getPayload());
                    assertNull(message.getDeadline());
                    assertEquals("synthetic-type", message.getMessageType());
                    assertEquals(ID, message.getCorrelationId());
                }
            }
            for (String path : Arrays.asList(PUSH, "/rest/private/devices", "/rest/private/groups",
                    "/rest/private/users", "/rest/private/settings")) {
                assertEquals(restricted ? 403 : 204, request("GET", path, token, (req, res) -> {
                    assertTrue(SecurityContext.get().isSuperAdmin());
                    ((HttpServletResponse) res).setStatus(204);
                }));
                assertTrue(cors);
            }
        }
    }

    @Test
    public void oversizedWorkerCredentialsDoNotUseTheSession() throws Exception {
        assertEquals(200, http("POST", PUSH, sizedToken(8191), body(APP).toString()));
        String oversized = sizedToken(8193);
        assertEquals(401, http("POST", PUSH, oversized, body(APP).toString()));
        assertEquals(403, request("GET", "/rest/private/devices", oversized, (req, res) -> fail()));
        assertEquals(1, sent.size());
        assertEquals(0, lookups);
    }

    @Test
    public void rejectsCombinedCredentialsAndNeverInvokesTheSession() throws Exception {
        String token = sign(claims());
        additionalHeader = "Bearer " + token;
        assertEquals(401, request("POST", PUSH, nativeTokens.createToken(admin, false), (a, b) -> fail()));
        additionalHeader = "Basic synthetic, Bearer " + token;
        assertEquals(401, request("POST", PUSH, null, (a, b) -> fail()));
        assertEquals(0, lookups);
    }

    @Test
    public void returnsFixedErrorsWithoutExposingFailuresOrWritingAuditContent() throws Exception {
        String token = sign(claims());
        String push = body(APP).toString();
        Logger audit = Logger.getLogger("AuditLogger");
        StringWriter records = new StringWriter();
        WriterAppender appender = new WriterAppender(new PatternLayout("%m%n"), records);
        audit.addAppender(appender);
        try {
            assertEquals(200, http("POST", PUSH, token, push));
            assertEquals(400, http("POST", PUSH, token, CONTENT));
            assertEquals(401, http("POST", PUSH, sign(claims().put("aud", "synthetic-other")), CONTENT));
            assertEquals(500, http("POST", PUSH, token, push.replace(DEVICE, "synthetic-failure")));
            assertEquals("", result);
            expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=LOOKUP_FAILED");
            failSend = true;
            assertEquals(500, http("POST", PUSH, token, push));
            assertEquals("", result);
            expect(Level.ERROR, ID + " stage=API transport=HTTP outcome=FAILED errorCode=SEND_FAILED");
            missingRow = true;
            assertEquals(403, http("POST", PUSH, token, push));
            assertEquals(503, http("PUT", "/rest/private/push-worker/restore", null, ""));
            missingRow = false;
            unavailable = true;
            assertEquals(503, http("PUT", "/rest/private/push-worker/deny", null, ""));
            expectWorkerAccessEvents();
            assertEquals(1, sent.size());
            assertTrue(records.toString().isEmpty());
            audit.info("audit-control");
            assertTrue(records.toString().contains("audit-control"));
        } finally {
            audit.removeAppender(appender);
        }
    }
}
