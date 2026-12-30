/*
 * Copyright (c) 2005 Henri Sivonen
 * Copyright (c) 2007-2018 Mozilla Foundation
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

package nu.validator.xml;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.GZIPInputStream;

import jakarta.servlet.http.HttpServletRequest;

import nu.validator.vendor.relaxng.datatype.DatatypeException;

import nu.validator.datatype.ContentSecurityPolicy;
import nu.validator.datatype.Html5DatatypeException;

import org.htmlunit.csp.Policy;
import nu.validator.io.BoundedInputStream;
import nu.validator.io.ObservableInputStream;
import nu.validator.io.StreamObserver;
import nu.validator.io.SystemIdIOException;
import nu.validator.io.RequestLimit;

import org.eclipse.jetty.client.HttpClient;
import org.eclipse.jetty.client.HttpClientTransport;
import org.eclipse.jetty.client.HttpRedirector;
import org.eclipse.jetty.client.transport.HttpClientTransportOverHTTP;
import org.eclipse.jetty.client.Request;
import org.eclipse.jetty.client.InputStreamResponseListener;
import org.eclipse.jetty.client.ProxyAuthenticationProtocolHandler;
import org.eclipse.jetty.client.WWWAuthenticationProtocolHandler;
import org.eclipse.jetty.http.HttpField;
import org.eclipse.jetty.http.HttpHeader;
import org.eclipse.jetty.io.ClientConnector;
import org.eclipse.jetty.util.SocketAddressResolver;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.xml.sax.EntityResolver;
import org.xml.sax.ErrorHandler;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import io.mola.galimatias.URL;
import io.mola.galimatias.GalimatiasParseException;

/**
 * @version $Id: PrudentHttpEntityResolver.java,v 1.1 2005/01/08 08:11:26
 *          hsivonen Exp $
 * @author hsivonen
 */
public class PrudentHttpEntityResolver
        implements EntityResolver, Closeable {

    private static final Logger log4j = LoggerFactory.getLogger(PrudentHttpEntityResolver.class);

    private static HttpClient client;

    private static boolean clientStarted = false;

    private static int connectionTimeoutMs;

    private static int socketTimeoutMs;

    private static int maxRequests;

    private long sizeLimit;

    private final ErrorHandler errorHandler;

    private int requestsLeft;

    private final Set<Request> unfinishedRequests = ConcurrentHashMap.newKeySet();

    private boolean allowRnc = false;

    private boolean allowCss = false;

    private boolean allowHtml = false;

    private boolean allowXhtml = false;

    private boolean acceptAllKnownXmlTypes = false;

    private boolean allowGenericXml = true;

    private final ContentTypeParser contentTypeParser;

    private static final List<String> FORBIDDEN_HOSTS = Arrays.asList( //
            "localhost", //
            "127.0.0.1", //
            "0.0.0.0", //
            "[::1]", //
            "[0:0:0:0:0:0:0:1]", //
            "[0000:0000:0000:0000:0000:0000:0000:0001]", //
            "[::]", //
            "[::0]", //
            "[0000:0000:0000:0000:0000:0000:0000:0000]", //
            "[0:0:0:0:0:0:0:0]" //
    );

    private static volatile boolean allowPrivateAddresses = false;

    private boolean allowForbiddenHosts = false;

    private boolean logUrls = true;

    private String userAgent;

    private Map<String, String> additionalRequestHeaders = new HashMap<>();

    private HttpServletRequest request;

    /**
     * Sets the timeouts of the HTTP client.
     *
     * @param connectionTimeout
     *            timeout until connection established in milliseconds. Zero
     *            means no timeout.
     * @param socketTimeout
     *            timeout for waiting for data in milliseconds. Zero means no
     *            timeout.
     * @param maxRequests
     *            maximum number of connections to a particular host
     */
    public static void setParams(int connectionTimeout, int socketTimeout,
            int maxRequests) {
        PrudentHttpEntityResolver.connectionTimeoutMs = connectionTimeout;
        PrudentHttpEntityResolver.socketTimeoutMs = socketTimeout;
        PrudentHttpEntityResolver.maxRequests = maxRequests;
        // Don't create any Jetty objects here - defer until first HTTP request
        client = null;
        clientStarted = false;
    }

    /**
     * Sets whether to allow requests to private and local addresses. That's safe only when whoever chooses the URLs is
     * also whoever runs the checker, as with the command-line checker.
     */
    public static void setAllowPrivateAddresses(boolean allow) {
        allowPrivateAddresses = allow;
    }

    private static boolean isForbiddenHostsAllowed() {
        return "true".equals(System.getProperty(
                "nu.validator.servlet.allow-forbidden-hosts"));
    }

    private static synchronized void ensureClientStarted() {
        if (!clientStarted) {
            if (client == null) {
                // Create the client on first use, to avoid Jetty logging during
                // initialization
                boolean promiscuousSSL = "true".equals(System.getProperty(
                        "nu.validator.xml.promiscuous-ssl", "true"));
                SslContextFactory.Client sslContextFactory;
                if (promiscuousSSL) {
                    sslContextFactory = new SslContextFactory.Client(true);
                } else {
                    sslContextFactory = new SslContextFactory.Client();
                }
                ClientConnector clientConnector = new ClientConnector();
                clientConnector.setSslContextFactory(sslContextFactory);
                HttpClientTransport transport = new
                    HttpClientTransportOverHTTP(clientConnector);
                client = new HttpClient(transport);
                // Set daemon thread pool, so JVM can exit when the main thread
                // completes. Create a thread factory that makes daemon threads.
                java.util.concurrent.ThreadFactory daemonThreadFactory = new
                    java.util.concurrent.ThreadFactory() {
                    private final java.util.concurrent.atomic.AtomicInteger
                        counter = new java.util.concurrent.atomic.AtomicInteger();
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread thread = new Thread(r, "vnu-http-" +
                                counter.incrementAndGet());
                        thread.setDaemon(true);
                        return thread;
                    }
                };
                org.eclipse.jetty.util.thread.QueuedThreadPool threadPool =
                    new org.eclipse.jetty.util.thread
                    .QueuedThreadPool(200, 8, 60000, -1,
                            new java.util.concurrent.LinkedBlockingQueue<Runnable>(),
                        null, daemonThreadFactory);
                threadPool.setName("vnu-http-client");
                client.setExecutor(threadPool);
                org.eclipse.jetty.util.thread.ScheduledExecutorScheduler
                    scheduler = new org.eclipse.jetty.util.thread
                    .ScheduledExecutorScheduler("vnu-http-scheduler", true);
                client.setScheduler(scheduler);
                client.setSocketAddressResolver(new PublicAddressResolver(
                        new SocketAddressResolver.Async(threadPool, scheduler,
                                client.getAddressResolutionTimeout()),
                        () -> allowPrivateAddresses
                                || isForbiddenHostsAllowed()));
                client.setFollowRedirects(true);
                client.setMaxConnectionsPerDestination(maxRequests);
                client.setMaxRequestsQueuedPerDestination(
                        Integer.parseInt(System.getProperty(
                                "nu.validator.servlet.max-total-connections",
                                "200")));
                client.setMaxRedirects(Integer.parseInt(System.getProperty(
                        "nu.validator.servlet.max-redirects", "20")));
                client.setConnectTimeout(connectionTimeoutMs);
                client.setIdleTimeout(socketTimeoutMs);
            }
            try {
                client.start();
                // Jetty registers these two when the client starts, so they
                // can only be removed afterwards. Each buffers up to 16 KB of
                // the body of a 401 or 407 response, looking for an
                // authentication challenge, and aborts the exchange with an
                // IllegalArgumentException once the body outgrows that. This
                // resolver never sends credentials, so the handlers can never
                // authenticate anything and only stand to fail. Without them,
                // such a response is reported by its status, as it is for
                // every other status the server declines to serve.
                client.getProtocolHandlers().remove(
                        WWWAuthenticationProtocolHandler.NAME);
                client.getProtocolHandlers().remove(
                        ProxyAuthenticationProtocolHandler.NAME);
                clientStarted = true;
            } catch (Exception e) {
                log4j.error("Failed to start HTTP client", e);
                throw new RuntimeException("Failed to start HTTP client", e);
            }
        }
    }

    /**
     * Closes the connections of all responses that weren't read to their end.
     */
    @Override
    public void close() {
        for (Request unfinished : unfinishedRequests) {
            unfinished.abort(new IOException("The response isn't needed."));
        }
    }

    public void setUserAgent(String ua) {
        userAgent = ua;
    }

    public void setLogUrls(boolean logUrls) {
        this.logUrls = logUrls;
    }

    public void setAdditionalRequestHeaders(Map<String, String> headers) {
        if (headers != null) {
            additionalRequestHeaders = new HashMap<>(headers);
        }
    }

    public void addRequestHeader(String name, String value) {
        if (name != null && value != null) {
            additionalRequestHeaders.put(name, value);
        }
    }

    public PrudentHttpEntityResolver(long sizeLimit, boolean laxContentType,
            ErrorHandler errorHandler, HttpServletRequest request) {
        this.request = request;
        this.sizeLimit = sizeLimit;
        this.requestsLeft = maxRequests;
        this.errorHandler = errorHandler;
        this.allowForbiddenHosts = isForbiddenHostsAllowed();
        this.contentTypeParser = new ContentTypeParser(errorHandler,
                laxContentType, this.allowRnc, this.allowHtml, this.allowXhtml,
                this.acceptAllKnownXmlTypes, this.allowGenericXml);
    }

    public PrudentHttpEntityResolver(long sizeLimit, boolean laxContentType,
            ErrorHandler errorHandler) {
        this(sizeLimit, laxContentType, errorHandler, null);
    }

    /**
     * @see org.xml.sax.EntityResolver#resolveEntity(java.lang.String,
     *      java.lang.String)
     */
    @Override
    public InputSource resolveEntity(String publicId, String systemId)
            throws SAXException, IOException {
        String allowedAddressType = System.getProperty(
            "nu.validator.servlet.allowed-address-type", "all");
        if ("none".equals(allowedAddressType)) {
            throw new IOException("URL-based checks are prohibited.");
        }
        if (requestsLeft > -1) {
            if (requestsLeft == 0) {
                throw new IOException(
                        "Number of permitted HTTP requests exceeded.");
            } else {
                requestsLeft--;
            }
        }
        RequestLimit.check();
        Request jettyRequest = null;
        try {
            URL url = null;
            try {
                url = URL.parse(systemId);
                if ("same-origin".equals(allowedAddressType)) {
                    URL currentURL = URL.parse(
                            request.getRequestURL().toString());
                    String currentURLOrigin = currentURL.scheme()
                            + currentURL.host() + currentURL.port();
                    String targetURLOrigin = url.scheme() + url.host()
                            + url.port();
                    if (!currentURLOrigin.equals(targetURLOrigin)) {
                        throw new IOException(
                                "Cross-origin requests are prohibited.");
                    }
                }
            } catch (GalimatiasParseException | StringIndexOutOfBoundsException e) {
                IOException ioe = (IOException) new IOException(
                        e.getMessage()).initCause(e);
                SAXParseException spe = new SAXParseException(e.getMessage(),
                        publicId, systemId, -1, -1, ioe);
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw ioe;
            }
            String scheme = url.scheme();
            if (!("http".equals(scheme) || "https".equals(scheme))) {
                String msg = "Unsupported URI scheme: “" + scheme
                        + "”.";
                SAXParseException spe = new SAXParseException(msg, publicId,
                        systemId, -1, -1, new IOException(msg));
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw spe;
            }
            systemId = url.toString();
            // Ensure the HTTP client is initialized before creating requests
            ensureClientStarted();
            try {
                jettyRequest = client.newRequest(systemId);
            } catch (IllegalArgumentException e) {
                SAXParseException spe = new SAXParseException(e.getMessage(),
                        publicId, systemId, -1, -1,
                        (IOException) new IOException(e.getMessage()).initCause(e));
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw spe;
            }
            if (!allowForbiddenHosts
                    && FORBIDDEN_HOSTS.contains(url.host().toHostString())) {
                throw new IOException( "Forbidden host.");
            }
            if (!PublicAddressResolver.isAllowedPort(url.port())) {
                throw new IOException("Forbidden port.");
            }
            jettyRequest.headers(headers -> {
                headers.put("User-Agent", userAgent);
                headers.put("Accept", buildAccept());
                headers.put("Accept-Encoding", "gzip");
                if (request != null && request.getAttribute(
                        "http://validator.nu/properties/accept-language") != null) {
                    headers.put("Accept-Language", (String) request.getAttribute(
                            "http://validator.nu/properties/accept-language"));
                }
                for (Map.Entry<String, String> entry :
                        additionalRequestHeaders.entrySet()) {
                    headers.put(entry.getKey(), entry.getValue());
                }
            });
            if (logUrls) {
                log4j.info(systemId);
            }
            try {
                if (url.port() > 65535) {
                    throw new IOException(
                            "Port number must be less than 65536.");
                }
            } catch (NumberFormatException e) {
                    throw new IOException(
                            "Port number must be less than 65536.");
            }
            final Request sentRequest = jettyRequest;
            InputStreamResponseListener listener = new InputStreamResponseListener();
            unfinishedRequests.add(sentRequest);
            if (RequestLimit.isSet()) {
                // A little later than the limit, so that a read that this ends
                // finds that the time is up.
                jettyRequest.timeout(
                        RequestLimit.remainingMillis(Long.MAX_VALUE - 100) + 100,
                        java.util.concurrent.TimeUnit.MILLISECONDS);
            }
            jettyRequest.onComplete(
                    result -> unfinishedRequests.remove(sentRequest));
            jettyRequest.send(listener);
            org.eclipse.jetty.client.Response response = listener.get(
                    RequestLimit.remainingMillis(socketTimeoutMs),
                    java.util.concurrent.TimeUnit.MILLISECONDS);
            boolean ignoreResponseStatus = false;
            if (request != null && request.getAttribute(
                    "http://validator.nu/properties/ignore-response-status") != null) {
                ignoreResponseStatus = (boolean) request.getAttribute(
                        "http://validator.nu/properties/ignore-response-status");
            }
            int statusCode = response.getStatus();
            if (new HttpRedirector(client).isRedirect(response)) {
                // The client follows redirects, so a redirect response gets
                // here only if following it failed. Jetty then hands back the
                // redirect response itself, and holds the failure until its
                // body is read -- which the status check below lets happen
                // when "checkerrorpages" turns it off. So report it now.
                String msg = redirectFailureMessage(response, listener);
                SAXParseException spe = new SAXParseException(msg, publicId,
                        systemId, -1, -1,
                        new SystemIdIOException(systemId, msg));
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw new ResourceNotRetrievableException(
                        String.format("%s: %s", systemId, msg));
            }
            if (statusCode != 200 && !ignoreResponseStatus) {
                String msg = "HTTP resource not retrievable."
                        + " The HTTP status from the remote server was: "
                        + statusCode + ".";
                SAXParseException spe = new SAXParseException(msg, publicId,
                        systemId, -1, -1,
                        new SystemIdIOException(systemId, msg));
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw new ResourceNotRetrievableException(
                        String.format("%s: %s", systemId, msg));
            }
            InputStream stream = listener.getInputStream();
            if (stream == null) {
                String msg = "Empty response.";
                SAXParseException spe = new SAXParseException(msg, publicId,
                        systemId, -1, -1,
                        new SystemIdIOException(systemId, msg));
                if (errorHandler != null) {
                    errorHandler.fatalError(spe);
                }
                throw new ResourceNotRetrievableException(
                        String.format("%s: %s", systemId, msg));
            }
            stream = RequestLimit.limit(stream);
            TypedInputSource is;
            HttpField ct = response.getHeaders().getField("Content-Type");
            String contentType = null;
            final String baseUri = systemId;
            if (ct != null) {
                contentType = ct.getValue();
            }
            is = contentTypeParser.buildTypedInputSource(baseUri, publicId,
                    contentType);
            HttpField cl = response.getHeaders().getField("Content-Language");
            if (cl != null) {
                is.setLanguage(cl.getValue().trim());
            }
            HttpField xuac = response.getHeaders().getField("X-UA-Compatible");
            if (xuac != null) {
                String val = xuac.getValue().trim();
                if (!"ie=edge".equalsIgnoreCase(val)) {
                    SAXParseException spe = new SAXParseException(
                            "X-UA-Compatible HTTP header must have the value “IE=edge”,"
                                    + " was “" + val + "”.",
                            publicId, systemId, -1, -1);
                    errorHandler.error(spe);
                }
            }
            HttpField csp = response.getHeaders().getField("Content-Security-Policy");
            if (csp != null) {
                String cspValue = csp.getValue().trim();
                try {
                    ContentSecurityPolicy.THE_INSTANCE.checkValid(cspValue);
                } catch (DatatypeException e) {
                    SAXParseException spe = new SAXParseException(
                            "Content-Security-Policy HTTP header: "
                                    + e.getMessage(), publicId, systemId, -1,
                            -1);
                    Html5DatatypeException ex5 = (Html5DatatypeException) e;
                    if (ex5.isWarning()) {
                        errorHandler.warning(spe);
                    } else {
                        errorHandler.error(spe);
                    }
                }
                // Store parsed CSP policy for enforcement checking
                if (request != null) {
                    try {
                        Policy policy = Policy.parseSerializedCSP(cspValue,
                                (severity, message, directiveIndex,
                                        valueIndex) -> {
                                    // Ignore parsing errors here - already reported above
                                });
                        request.setAttribute(
                                "http://validator.nu/properties/csp-policy",
                                policy);
                    } catch (IllegalArgumentException e) {
                        // Ignore - policy parsing failed, already reported above
                    }
                }
            }
            if (sizeLimit > -1) {
                stream = new BoundedInputStream(stream, sizeLimit, baseUri);
            }
            HttpField ce = response.getHeaders().getField("Content-Encoding");
            if (ce != null) {
                String val = ce.getValue().trim();
                if ("gzip".equalsIgnoreCase(val)
                        || "x-gzip".equalsIgnoreCase(val)) {
                    stream = new GZIPInputStream(stream);
                    if (sizeLimit > -1) {
                        stream = new BoundedInputStream(stream, sizeLimit,
                                baseUri);
                    }
                }
            }
            is.setByteStream(new ObservableInputStream(stream,
                    new StreamObserver() {
                        private final Logger log4j = LoggerFactory.getLogger("nu.validator.xml.PrudentEntityResolver.StreamObserver");
                        @Override
                        public void closeCalled() {
                            log4j.debug("closeCalled");
                        }
                        @Override
                        public void exceptionOccurred(Exception ex)
                                throws IOException {
                            abort(sentRequest, ex);
                            if (ex instanceof SystemIdIOException) {
                                throw (SystemIdIOException) ex;
                            } else if (ex instanceof IOException) {
                                IOException ioe = (IOException) ex;
                                throw new SystemIdIOException(baseUri,
                                        ioe.getMessage(), ioe);
                            } else if (ex instanceof RuntimeException) {
                                throw (RuntimeException) ex;
                            } else {
                                throw new RuntimeException(
                                        "API contract violation. Wrong exception type.",
                                        ex);
                            }
                        }
                        @Override
                        public void finalizerCalled() {
                            log4j.debug("finalizerCalled");
                        }
                    }));
            return is;
        } catch (InterruptedException | java.util.concurrent.TimeoutException
                | java.util.concurrent.ExecutionException e) {
            abort(jettyRequest, e);
            if (e.getCause() instanceof PublicAddressResolver.ForbiddenAddressException) {
                throw new IOException(e.getCause().getMessage() + ".", e);
            }
            RequestLimit.check();
            throw new SystemIdIOException(systemId,
                    "HTTP request failed: " + e.getMessage(), e);
        } catch (IOException | RuntimeException | SAXException e) {
            abort(jettyRequest, e);
            throw e;
        }
    }

    // Otherwise, the rest of the response keeps the connection in use.
    private static void abort(Request request, Exception e) {
        if (request != null) {
            request.abort(e);
        }
    }

    /**
     * Describes why the client couldn't follow a redirect response.
     */
    private String redirectFailureMessage(
            org.eclipse.jetty.client.Response response,
            InputStreamResponseListener listener) {
        String prefix = "HTTP resource not retrievable. ";
        String location = response.getHeaders().get(HttpHeader.LOCATION);
        if (location == null) {
            return prefix + "The remote server sent a " + response.getStatus()
                    + " redirect with no Location header.";
        }
        prefix += "The remote server redirected to “" + location
                + "”";
        try {
            URL target = URL.parse(
                    URL.parse(response.getRequest().getURI().toString()),
                    location);
            String scheme = target.scheme();
            if (!("http".equals(scheme) || "https".equals(scheme))) {
                return prefix + ", which isn't an http or https URL.";
            }
        } catch (GalimatiasParseException | RuntimeException e) {
            return prefix + ", which isn't a valid URL.";
        }
        String reason = null;
        try {
            Throwable failure = listener.await(socketTimeoutMs,
                    java.util.concurrent.TimeUnit.MILLISECONDS).getFailure();
            if (failure != null) {
                reason = failure.getMessage();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.TimeoutException e) {
            // Report the redirect without a reason.
        }
        if (reason == null || reason.isEmpty()) {
            return prefix + ", which couldn't be followed.";
        }
        return prefix + ", which couldn't be followed: " + reason + ".";
    }

    /**
     * @return Returns the allowRnc.
     */
    public boolean isAllowRnc() {
        return allowRnc;
    }

    /**
     * @param allowRnc
     *            The allowRnc to set.
     */
    public void setAllowRnc(boolean allowRnc) {
        this.allowRnc = allowRnc;
        this.contentTypeParser.setAllowRnc(allowRnc);
    }

    /**
     * @return Returns the allowCss.
     */
    public boolean isAllowCss() {
        return allowCss;
    }

    /**
     * @param allowCss
     *            The allowCss to set.
     */
    public void setAllowCss(boolean allowCss) {
        this.allowCss = allowCss;
        this.contentTypeParser.setAllowCss(allowCss);
    }

    /**
     * @param allowHtml
     */
    public void setAllowHtml(boolean allowHtml) {
        this.allowHtml = allowHtml;
        this.contentTypeParser.setAllowHtml(allowHtml);
    }

    /**
     * Returns the acceptAllKnownXmlTypes.
     *
     * @return the acceptAllKnownXmlTypes
     */
    public boolean isAcceptAllKnownXmlTypes() {
        return acceptAllKnownXmlTypes;
    }

    /**
     * Sets the acceptAllKnownXmlTypes.
     *
     * @param acceptAllKnownXmlTypes
     *            the acceptAllKnownXmlTypes to set
     */
    public void setAcceptAllKnownXmlTypes(boolean acceptAllKnownXmlTypes) {
        this.acceptAllKnownXmlTypes = acceptAllKnownXmlTypes;
        this.contentTypeParser.setAcceptAllKnownXmlTypes(acceptAllKnownXmlTypes);
    }

    /**
     * Returns the allowGenericXml.
     *
     * @return the allowGenericXml
     */
    public boolean isAllowGenericXml() {
        return allowGenericXml;
    }

    /**
     * Sets the allowGenericXml.
     *
     * @param allowGenericXml
     *            the allowGenericXml to set
     */
    public void setAllowGenericXml(boolean allowGenericXml) {
        this.allowGenericXml = allowGenericXml;
        this.contentTypeParser.setAllowGenericXml(allowGenericXml);
    }

    /**
     * Returns the allowXhtml.
     *
     * @return the allowXhtml
     */
    public boolean isAllowXhtml() {
        return allowXhtml;
    }

    /**
     * Sets the allowXhtml.
     *
     * @param allowXhtml
     *            the allowXhtml to set
     */
    public void setAllowXhtml(boolean allowXhtml) {
        this.allowXhtml = allowXhtml;
        this.contentTypeParser.setAllowXhtml(allowXhtml);
    }

    private String buildAccept() {
        return "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8";
    }

    /**
     * Returns the allowHtml.
     *
     * @return the allowHtml
     */
    public boolean isAllowHtml() {
        return allowHtml;
    }

    public boolean isOnlyHtmlAllowed() {
        return !isAllowGenericXml() && !isAllowRnc() && !isAllowCss()
                && !isAllowXhtml();
    }

    public class ResourceNotRetrievableException extends SAXException {
        public ResourceNotRetrievableException(String message) {
            super(message);
        }
    }
}
