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

package nu.validator.xml.test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

import nu.validator.xml.PrudentHttpEntityResolver;

/**
 * Tests that the checker makes no requests to private or local addresses, however the URL names them.
 */
public class ForbiddenHostsTest {

    private static final String ALLOW = "nu.validator.servlet.allow-forbidden-hosts";

    private static int passed = 0;

    private static int failed = 0;

    private static void expect(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + " (" + detail + ")");
        }
    }

    private static String fetch(String url) {
        try {
            byte[] body = new PrudentHttpEntityResolver(-1, true,
                    null).resolveEntity(null, url).getByteStream().readAllBytes();
            return new String(body, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    public static void main(String[] args) throws IOException {
        PrudentHttpEntityResolver.setParams(2000, 2000, 100);
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(
                new InetSocketAddress((InetAddress) null, 0), 0);
        int port = server.getAddress().getPort();
        server.createContext("/", exchange -> {
            requests.incrementAndGet();
            exchange.getResponseHeaders().add("Content-Type", "text/html");
            exchange.sendResponseHeaders(200, 6);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write("secret".getBytes(StandardCharsets.UTF_8));
            }
        });
        // The property is read for each connection, so unsetting it here makes only the redirect's target forbidden.
        server.createContext("/redirect", exchange -> {
            System.clearProperty(ALLOW);
            exchange.getResponseHeaders().add("Location",
                    "http://[::ffff:127.0.0.1]:" + port + "/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();

        for (String host : new String[] { "localhost", "127.0.0.1",
                "localhost.", "LOCALHOST.", "127.0.0.2", "127.1",
                "2130706433", "[::1]", "[::ffff:127.0.0.1]",
                "[::ffff:7f00:1]", "[::127.0.0.1]", "[64:ff9b::127.0.0.1]",
                "[2002:7f00:1::]", "0.0.0.0", "[::]" }) {
            String result = fetch("http://" + host + ":" + port + "/");
            expect(host, result.endsWith("Forbidden host."), result);
        }
        for (String host : new String[] { "10.0.0.1", "172.16.0.1",
                "172.31.255.255", "192.168.0.1", "169.254.169.254",
                "168.63.129.16", "100.64.0.1", "198.18.0.1", "192.0.2.1",
                "198.51.100.1", "203.0.113.1", "224.0.0.1", "255.255.255.255",
                "[2001::1]", "[2001:2::1]", "[2001:db8::1]", "[3fff::1]",
                "[fe80::1]", "[fc00::1]", "[fd00:ec2::254]", "[ff02::1]" }) {
            String result = fetch("http://" + host + "/");
            expect(host, result.endsWith("Forbidden host."), result);
        }
        expect("no requests made", requests.get() == 0, requests.toString());
        String result = fetch("http://localhost.:22/");
        expect("forbidden port", result.endsWith("Forbidden port."), result);

        System.setProperty(ALLOW, "true");
        result = fetch("http://localhost.:" + port + "/");
        expect("allowed by the system property", "secret".equals(result),
                result);
        requests.set(0);
        result = fetch("http://127.0.0.1:" + port + "/redirect");
        expect("redirect", result.contains("Forbidden host")
                && requests.get() == 0, result);

        result = fetch("http://127.0.0.2:" + port + "/");
        expect("forbidden again without the system property",
                result.endsWith("Forbidden host."), result);
        server.stop(0);

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }
}
