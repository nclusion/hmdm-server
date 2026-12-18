package com.hmdm.notification;

import com.hmdm.plugin.persistence.mapper.PluginMapper;
import com.hmdm.plugin.rest.PluginAccessFilter;
import com.hmdm.plugin.service.PluginStatusCache;
import com.hmdm.plugins.audit.rest.filter.AuditFilter;
import com.hmdm.rest.filter.PrivateIPFilter;
import com.hmdm.security.jwt.JWTFilter;
import com.hmdm.security.jwt.TokenProvider;
import org.apache.log4j.Level;
import org.junit.Test;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collections;

import static org.junit.Assert.fail;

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
}
