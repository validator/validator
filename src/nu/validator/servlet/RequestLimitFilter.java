/*
 * Copyright (c) 2026 Mozilla Foundation
 *
 * Permission is hereby granted, free of charge, to any person obtaining a
 * copy of this software and associated documentation files (the "Software"),
 * to deal in the Software without restriction, including without limitation
 * the rights to use, copy, modify, merge, publish, distribute, sublicense,
 * and/or sell copies of the Software, and to permit persons to whom the
 * Software is furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in
 * all copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL
 * THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING
 * FROM, OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
 * DEALINGS IN THE SOFTWARE.
 */

package nu.validator.servlet;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.FilterConfig;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.ServletOutputStream;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.WriteListener;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpServletResponseWrapper;

import nu.validator.io.RequestLimit;

/**
 * Limits what one request may use. This has to be the first filter,
 * since the others read the body of the request.
 */
public final class RequestLimitFilter implements Filter {

    private static final long LIMIT_MILLIS = parseLimit(System.getProperty(
            "nu.validator.servlet.check-timeout", "30000"));

    private static long parseLimit(String value) {
        long max = TimeUnit.DAYS.toMillis(365);
        long millis = Long.parseLong(value);
        return millis <= 0 ? max : Math.min(millis, max);
    }

    @Override
    public void init(FilterConfig config) throws ServletException {
    }

    @Override
    public void destroy() {
    }

    @Override
    public void doFilter(ServletRequest request, ServletResponse response,
            FilterChain chain) throws IOException, ServletException {
        RequestLimit.start(LIMIT_MILLIS);
        try {
            LimitedResponse limitedResponse = new LimitedResponse(
                    (HttpServletResponse) response);
            chain.doFilter(new LimitedRequest((HttpServletRequest) request),
                    limitedResponse);
            // If the servlet ignored this, the client would take what it got
            // for the whole response.
            if (limitedResponse.failure != null) {
                throw limitedResponse.failure;
            }
        } finally {
            RequestLimit.clear();
        }
    }

    private static final class LimitedRequest
            extends HttpServletRequestWrapper {

        private ServletInputStream stream;

        LimitedRequest(HttpServletRequest request) {
            super(request);
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            if (stream == null) {
                stream = new DelegatingServletInputStream(
                        RequestLimit.limit(super.getInputStream()));
            }
            return stream;
        }
    }

    private static final class LimitedResponse
            extends HttpServletResponseWrapper {

        private ServletOutputStream stream;

        private IOException failure;

        LimitedResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public ServletOutputStream getOutputStream() throws IOException {
            if (stream == null) {
                stream = new LimitedOutputStream(super.getOutputStream());
            }
            return stream;
        }

        private void write(RequestLimit.Output output) throws IOException {
            try {
                RequestLimit.write(output);
            } catch (IOException e) {
                failure = e;
                throw e;
            }
        }

        private final class LimitedOutputStream extends ServletOutputStream {

            private final ServletOutputStream delegate;

            LimitedOutputStream(ServletOutputStream delegate) {
                this.delegate = delegate;
            }

            @Override
            public void write(int b) throws IOException {
                LimitedResponse.this.write(() -> delegate.write(b));
            }

            @Override
            public void write(byte[] b, int off, int len) throws IOException {
                LimitedResponse.this.write(() -> delegate.write(b, off, len));
            }

            @Override
            public void flush() throws IOException {
                LimitedResponse.this.write(() -> delegate.flush());
            }

            @Override
            public void close() throws IOException {
                LimitedResponse.this.write(() -> delegate.close());
            }

            @Override
            public boolean isReady() {
                return delegate.isReady();
            }

            @Override
            public void setWriteListener(WriteListener listener) {
                delegate.setWriteListener(listener);
            }
        }
    }
}
