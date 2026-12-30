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

package nu.validator.servlet.test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;

/**
 * Tests that a small request can't make the checker store much more than the
 * size limit.
 */
public class RequestSizeTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static int passed = 0;

    private static int failed = 0;

    private static String base;

    public static void main(String[] args) throws Exception {
        // Otherwise, the threads of the service would keep this running.
        Thread.currentThread().setUncaughtExceptionHandler((thread, e) -> {
            e.printStackTrace();
            System.exit(1);
        });
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        base = "http://127.0.0.1:" + port;
        System.setProperty("nu.validator.servlet.bind-address", "127.0.0.1");
        // By name, since the war is compiled without the classes that Main needs
        Class.forName("nu.validator.servlet.Main").getMethod("main",
                String[].class).invoke(null, (Object) new String[] {
                        Integer.toString(port) });

        String field = "--b\r\nContent-Disposition: form-data; name=\"a%d\"\r\n"
                + "\r\n" + "x".repeat(2000) + "\r\n";
        StringBuilder form = new StringBuilder();
        for (int i = 0; i < 1100; i++) {
            form.append(String.format(field, i));
        }
        form.append("--b\r\nContent-Disposition: form-data; name=\"content\""
                + "\r\n\r\nx\r\n--b--\r\n");
        String type = "multipart/form-data; boundary=b";
        String limit = "exceeds limit";
        expect("large form", limit, post("/", type, null, bytes(form)));
        expect("compressed large form", limit,
                post("/", type, "gzip", gzip(bytes(form))));
        expect("doubly compressed large form", limit,
                post("/", type, "gzip, gzip", gzip(gzip(bytes(form)))));

        StringBuilder unclosed = new StringBuilder("<!DOCTYPE html><p>");
        for (int i = 0; i < 2000; i++) {
            unclosed.append("<b class=a" + i + ">");
        }
        unclosed.append("</p>" + "<p>x</p>".repeat(2000));
        expect("parse tree with repeated elements", "Too many errors",
                post("/parsetree/", "text/html", null, bytes(unclosed)));
        expect("parse tree", "| <html>", post("/parsetree/", "text/html", null,
                bytes("<!DOCTYPE html><p><b>x</p><p>x</p>")));

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }

    private static byte[] bytes(CharSequence text) {
        return text.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] gzip(byte[] content) throws IOException {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (GZIPOutputStream gzip = new GZIPOutputStream(compressed)) {
            gzip.write(content);
        }
        return compressed.toByteArray();
    }

    private static String post(String path, String type, String encoding,
            byte[] body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create(base + path)).header("Content-Type", type).POST(
                        HttpRequest.BodyPublishers.ofByteArray(body));
        if (encoding != null) {
            request.header("Content-Encoding", encoding);
        }
        return CLIENT.sendAsync(request.build(),
                HttpResponse.BodyHandlers.ofString()).get(120,
                        TimeUnit.SECONDS).body();
    }

    private static void expect(String name, String expected, String response) {
        if (response.contains(expected)) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + " (" + response.substring(0,
                    Math.min(500, response.length())) + ")");
        }
    }
}
