package com.hmdm.rest.filter;

import org.junit.Assert;
import org.junit.Test;

import javax.servlet.FilterChain;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

/**
 * <p>Tests that {@link PathParameterFilter} rejects a request whose raw URI holds a path parameter (<code>;</code> or
 * <code>%3B</code>). Guice matches its filters against the raw URI, but Tomcat and Jersey strip path parameters, so
 * such a request could skip the authentication filter and still reach the resource.</p>
 *
 * <p>The servlet objects are JDK proxy stubs: the Mockito 1.x on the test classpath cannot create mocks on
 * Java 17.</p>
 */
public class PathParameterFilterTest {

    @Test
    public void rejectsSemicolonPathParameter() throws Exception {
        assertRejected("/rest/private;x/update");
    }

    @Test
    public void rejectsEncodedSemicolonInUpperCase() throws Exception {
        assertRejected("/rest/private%3Bx/update");
    }

    @Test
    public void rejectsEncodedSemicolonInLowerCase() throws Exception {
        assertRejected("/rest/private%3bx/update");
    }

    @Test
    public void rejectsSessionIdPathParameter() throws Exception {
        assertRejected("/files;jsessionid=1/a.apk");
    }

    @Test
    public void passesPrivatePathWithoutPathParameter() throws Exception {
        assertPassed("/rest/private/update");
    }

    @Test
    public void passesPublicPathWithoutPathParameter() throws Exception {
        assertPassed("/rest/public/sync/configuration/abc");
    }

    private static void assertRejected(String requestUri) throws Exception {
        Exchange exchange = filter(requestUri);
        Assert.assertEquals(1, exchange.errors.size());
        Assert.assertEquals(Integer.valueOf(HttpServletResponse.SC_BAD_REQUEST), exchange.errors.get(0));
        Assert.assertEquals(0, exchange.chainCalls);
    }

    private static void assertPassed(String requestUri) throws Exception {
        Exchange exchange = filter(requestUri);
        Assert.assertTrue(exchange.errors.isEmpty());
        Assert.assertEquals(1, exchange.chainCalls);
    }

    private static Exchange filter(String requestUri) throws Exception {
        Exchange exchange = new Exchange();
        HttpServletRequest request = stub(HttpServletRequest.class, (method, args) ->
                "getRequestURI".equals(method) ? requestUri : null);
        HttpServletResponse response = stub(HttpServletResponse.class, (method, args) -> {
            if ("sendError".equals(method)) {
                exchange.errors.add((Integer) args[0]);
            }
            return null;
        });
        FilterChain chain = stub(FilterChain.class, (method, args) -> {
            if ("doFilter".equals(method)) {
                exchange.chainCalls++;
            }
            return null;
        });

        new PathParameterFilter().doFilter(request, response, chain);
        return exchange;
    }

    private static <T> T stub(Class<T> type, Answer answer) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (self, method, args) -> answer.answer(method.getName(), args)));
    }

    private interface Answer {
        Object answer(String method, Object[] args);
    }

    private static final class Exchange {
        final List<Integer> errors = new ArrayList<>();
        int chainCalls;
    }
}
