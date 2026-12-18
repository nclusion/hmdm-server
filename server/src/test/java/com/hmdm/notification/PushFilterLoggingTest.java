package com.hmdm.notification;

import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.rest.PluginAccessFilter;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.rest.filter.AuditFilter;
import com.hmdm.rest.filter.PrivateIPFilter;
import com.hmdm.security.jwt.JWTFilter;
import com.hmdm.security.jwt.TokenProvider;
import com.hmdm.util.BackgroundTaskRunnerService;
import org.apache.log4j.Level;
import org.apache.log4j.Logger;
import org.apache.log4j.PatternLayout;
import org.apache.log4j.WriterAppender;
import org.junit.Test;

import javax.servlet.ServletInputStream;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.StringWriter;
import java.util.Collections;

import static org.junit.Assert.*;

public class PushFilterLoggingTest extends PushLogCapture {
    @Test
    public void preDispatchRejectionsAndExceptionsHideHeadersPathsAndBodies() throws Exception {
        HttpServletRequest request = proxy(HttpServletRequest.class, (self, method, args) -> {
            switch (method.getName()) {
                case "getMethod": return "POST";
                case "getRequestURI": return "/rest/private/push";
                case "getContextPath": return "";
                case "getServletPath": return "/rest/plugins/push/private/" + DEVICE;
                case "getRemoteAddr": return "192.0.2.10";
                case "getLocalAddr": return "192.0.2.11";
                case "getHeader": return "Bearer synthetic-invalid";
                default: return null;
            }
        });
        HttpServletResponse response = proxy(HttpServletResponse.class, (self, method, args) -> null);
        new JWTFilter(new TokenProvider(), null).doFilter(request, response, (req, resp) -> {});
        new PrivateIPFilter("192.0.2.1", "", "").doFilter(request, response, (req, resp) -> fail());
        PluginMapper mapper = proxy(PluginMapper.class, (self, method, args) -> Collections.emptyList());
        PluginStatusCache cache = new PluginStatusCache(mapper) {
            @Override public boolean isPluginDisabled(String id) { return "push".equals(id); }
        };
        new PluginAccessFilter(cache).doFilter(request, response, (req, resp) -> fail());
        new AuditFilter(null, null, cache, "", "").doFilter(request, response, (req, resp) -> {
            throw new IOException(CONTENT);
        });
        expect(Level.ERROR, "errorCode=REQUEST_FAILED");
        expect(Level.INFO, "errorCode=INVALID_TOKEN");
        expect(Level.INFO, "errorCode=ADDRESS_BLOCKED");
        expect(Level.INFO, "errorCode=PLUGIN_DISABLED");
    }

    @Test
    public void sendRoutesDoNotProduceAuditRecords() throws Exception {
        PluginMapper mapper = proxy(PluginMapper.class, (self, method, args) -> Collections.emptyList());
        PluginStatusCache enabled = new PluginStatusCache(mapper) {
            @Override public boolean isPluginDisabled(String id) { return false; }
        };
        AuditFilter filter = new AuditFilter(null, new BackgroundTaskRunnerService() {
            @Override public void submitTask(Runnable task) {}
        }, enabled, "", "");
        Logger audit = Logger.getLogger("AuditLogger");
        StringWriter records = new StringWriter();
        WriterAppender appender = new WriterAppender(new PatternLayout("%m%n"), records);
        audit.addAppender(appender);
        try {
            auditRequest(filter, "POST", "/rest/private/push", CONTENT);
            auditRequest(filter, "POST", "/rest/plugins/push/private/send", CONTENT);
            auditRequest(filter, "POST", "/rest/plugins/messaging/private/send", CONTENT);
            assertEquals("", records.toString());

            // Exercise an audited control without the unrelated request tracing at TRACE.
            Logger.getRootLogger().setLevel(Level.INFO);
            auditRequest(filter, "PUT", "/rest/private/devices", "{}");
            assertTrue(records.toString().contains("plugin.audit.action.update.device"));
        } finally {
            audit.removeAppender(appender);
        }
    }

    private void auditRequest(AuditFilter filter, String method, String path, String body) throws Exception {
        ByteArrayInputStream data = new ByteArrayInputStream(body.getBytes("UTF-8"));
        HttpServletRequest request = proxy(HttpServletRequest.class, (self, call, args) -> {
            switch (call.getName()) {
                case "getMethod": return method;
                case "getRequestURI": return path;
                case "getContextPath": return "";
                case "getRemoteAddr": return "192.0.2.10";
                case "getLocalAddr": return "192.0.2.11";
                case "getInputStream": return new ServletInputStream() {
                    @Override public int read() { return data.read(); }
                };
                default: return null;
            }
        });
        HttpServletResponse response = proxy(HttpServletResponse.class, (self, call, args) -> null);
        filter.doFilter(request, response, (req, resp) -> ((HttpServletResponse) resp).setStatus(204));
    }
}
