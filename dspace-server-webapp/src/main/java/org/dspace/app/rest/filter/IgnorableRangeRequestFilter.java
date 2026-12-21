/**
 * The contents of this file are subject to the license and copyright
 * detailed in the LICENSE and NOTICE files at the root of the source
 * tree and available online at
 *
 * http://www.dspace.org/license/
 */
package org.dspace.app.rest.filter;

import static org.dspace.app.rest.utils.HttpHeadersInitializer.IGNORE_RANGE;

import java.io.IOException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import org.springframework.http.HttpHeaders;

/**
 * Hides request headers that no longer apply. Spring reads them again after the controller has returned, so it is
 * not enough that the controller ignores them.
 * <ul>
 *   <li>Range, once a controller has marked the request, e.g. when If-Range no longer matches.</li>
 *   <li>If-Unmodified-Since next to an If-Match (RFC 9110 section 13.1.4).</li>
 * </ul>
 *
 * @see org.dspace.app.rest.utils.HttpHeadersInitializer#IGNORE_RANGE
 */
public class IgnorableRangeRequestFilter implements Filter {

    @Override
    public void init(FilterConfig filterConfig) throws ServletException {
        //noop
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
        throws IOException, ServletException {
        if (request instanceof HttpServletRequest httpRequest
            && (httpRequest.getHeader(HttpHeaders.RANGE) != null
                || httpRequest.getHeader(HttpHeaders.IF_UNMODIFIED_SINCE) != null)) {
            chain.doFilter(new IgnorableRangeRequest(httpRequest), response);
        } else {
            chain.doFilter(request, response);
        }
    }

    @Override
    public void destroy() {
        //noop
    }

    /**
     * Hides the Range header once the request has been marked with {@code IGNORE_RANGE}, and If-Unmodified-Since
     * when there is an If-Match.
     */
    private static class IgnorableRangeRequest extends HttpServletRequestWrapper {

        IgnorableRangeRequest(HttpServletRequest request) {
            super(request);
        }

        private boolean rangeIgnored() {
            return Boolean.TRUE.equals(getAttribute(IGNORE_RANGE));
        }

        private boolean hides(String headerName) {
            return HttpHeaders.RANGE.equalsIgnoreCase(headerName) && rangeIgnored()
                || HttpHeaders.IF_UNMODIFIED_SINCE.equalsIgnoreCase(headerName)
                    && super.getHeader(HttpHeaders.IF_MATCH) != null;
        }

        @Override
        public String getHeader(String name) {
            return hides(name) ? null : super.getHeader(name);
        }

        @Override
        public long getDateHeader(String name) {
            return hides(name) ? -1 : super.getDateHeader(name);
        }

        @Override
        public Enumeration<String> getHeaders(String name) {
            return hides(name) ? Collections.emptyEnumeration() : super.getHeaders(name);
        }

        @Override
        public Enumeration<String> getHeaderNames() {
            List<String> names = Collections.list(super.getHeaderNames());
            names.removeIf(this::hides);
            return Collections.enumeration(names);
        }
    }
}
