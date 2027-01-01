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
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Tests that requests which need too much memory are stopped before the
 * checker runs out of it.
 */
public class RequestMemoryTest {

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    private static final String STOPPED = "too much memory";

    private static final String RAN_OUT = "Checking ran out of memory.";

    private static int passed = 0;

    private static int failed = 0;

    private static URI checker;

    public static void main(String[] args) throws Exception {
        // Otherwise, the threads of the service would keep this running.
        Thread.currentThread().setUncaughtExceptionHandler((thread, e) -> {
            e.printStackTrace();
            System.exit(1);
        });
        if (args.length == 0) {
            // In a JVM of its own, with a small heap
            System.exit(new ProcessBuilder(
                    Path.of(System.getProperty("java.home"), "bin",
                            "java").toString(),
                    "-Xmx400m", "-cp", System.getProperty("java.class.path"),
                    "-Dnu.validator.servlet.bind-address=127.0.0.1",
                    "-Dnu.validator.servlet.check-timeout=300000",
                    RequestMemoryTest.class.getName(),
                    "run").inheritIO().start().waitFor());
        }
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        checker = URI.create("http://127.0.0.1:" + port
                + "/?out=gnu&filterpattern=%5B%5ECO%5D.*");
        // By name, since the war is compiled without the classes that Main needs
        Class.forName("nu.validator.servlet.Main").getMethod("main",
                String[].class).invoke(null,
                        (Object) new String[] { Integer.toString(port) });

        String start = "<!DOCTYPE html><html lang=en><title>t</title><p>";
        // The HTML parser repeats the unclosed element in each paragraph, and
        // the checker stores its attributes each time.
        StringBuilder attributes = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            attributes.append(" data-a").append(i);
        }
        String unclosed = start.replace("<p>", "<p role=list>")
                + "<b id=x role=button" + attributes + ">x</p>";
        String large = unclosed + "<p role=list>x</p>".repeat(2500);
        String small = start + "x";
        expect("large", post(large).get(300, TimeUnit.SECONDS), true);
        expect("small after large", post(small).get(300, TimeUnit.SECONDS),
                false);
        String medium = start + "<img alt=\"\" src=a width=\"" + "1".repeat(1900000)
                + "\">";
        for (int i = 0; i < 3; i++) {
            expect("large", post(large).get(300, TimeUnit.SECONDS), true);
            expect("medium after large",
                    post(medium).get(300, TimeUnit.SECONDS), false);
        }
        List<CompletableFuture<String>> responses = new ArrayList<>();
        for (String element : new String[] { "<b aria-activedescendant",
                "<b role=list aria-owns", "<b itemscope itemref",
                "<table><tr><td headers" }) {
            for (int i = 0; i < 4; i++) {
                responses.add(post(start + element + "=\""
                        + "a ".repeat(950000) + "\">x"));
            }
            for (CompletableFuture<String> response : responses) {
                expect(element + " at the same time as others",
                        response.get(300, TimeUnit.SECONDS), false);
            }
            responses.clear();
        }
        StringBuilder images = new StringBuilder();
        StringBuilder imports = new StringBuilder();
        for (int i = 1; i <= 130000; i++) {
            images.append(i).append(' ').append(i).append("w,");
            imports.append('"').append(i).append("\":\"/\",");
        }
        for (String document : new String[] {
                "<style>" + "a ".repeat(950000) + "</style>",
                "<b role=\"" + "a ".repeat(950000) + "\">x",
                "<img alt=a src=a sizes=1px srcset=\"" + images + "a 1000000w\">",
                "<script type=importmap>{\"imports\":{" + imports
                        + "\"a\":\"/\"}}</script>" }) {
            for (int i = 0; i < 8; i++) {
                responses.add(post(start + document));
            }
            for (CompletableFuture<String> response : responses) {
                report(document.substring(0, 20) + " at the same time as others",
                        response.get(300, TimeUnit.SECONDS), true);
            }
            responses.clear();
        }
        // One token this long can use up the memory between two checks. But that
        // must never look like a style sheet without errors.
        for (int i = 0; i < 8; i++) {
            responses.add(post(start + "<style>/*" + "a ".repeat(950000)
                    + "*/a{color:nope}</style>"));
        }
        for (CompletableFuture<String> response : responses) {
            String messages = response.get(300, TimeUnit.SECONDS);
            report("error after a long comment in a style sheet",
                    messages.replace(RAN_OUT, ""),
                    messages.contains("nope") || messages.contains(STOPPED)
                            || messages.contains(RAN_OUT));
        }
        responses.clear();
        for (int i = 0; i < 8; i++) {
            responses.add(post(large));
        }
        Thread.sleep(500);
        CompletableFuture<String> other = post(small);
        for (CompletableFuture<String> response : responses) {
            expect("large at the same time as others",
                    response.get(300, TimeUnit.SECONDS), true);
        }
        expect("small at the same time as large",
                other.get(300, TimeUnit.SECONDS), false);

        // Each of these fits in memory, but all of them together don't.
        StringBuilder unread = new StringBuilder(unclosed
                + "<p role=list>x</p>".repeat(200));
        for (int i = 0; i < 200; i++) {
            String name = "z" + i + "y".repeat(3000);
            unread.append("<p role=list><" + name + ">x</" + name + "></p>");
        }
        List<Socket> clients = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            clients.add(postWithoutReading(port, unread.toString()));
        }
        for (int i = 0; i < 60; i++) {
            expect("small while clients don't read",
                    post(small).get(300, TimeUnit.SECONDS), false);
            Thread.sleep(250);
        }
        int results = 0;
        for (Socket client : clients) {
            String response = read(client);
            report("client that starts to read", response, true);
            if (response.startsWith("HTTP/1.1 200 ")) {
                results++;
            }
        }
        report("results for clients that start to read", "" + results,
                results > 0);

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }

    private static Socket postWithoutReading(int port, String document)
            throws IOException {
        Socket client = new Socket();
        client.setReceiveBufferSize(4096);
        client.connect(new InetSocketAddress("127.0.0.1", port));
        byte[] request = ("POST /?out=gnu HTTP/1.1\r\nHost: a\r\n"
                + "User-Agent: a\r\nConnection: close\r\nContent-Type: text/html; charset=utf-8\r\n"
                + "Content-Length: " + document.length() + "\r\n\r\n"
                + document).getBytes(StandardCharsets.US_ASCII);
        // The checker can stop reading while it waits to send its messages.
        Thread sender = new Thread(() -> {
            try {
                client.getOutputStream().write(request);
            } catch (IOException e) {
                // The checker closed the connection, or the test did.
            }
        });
        sender.setDaemon(true);
        sender.start();
        return client;
    }

    private static String read(Socket client) throws IOException {
        client.setSoTimeout(60000);
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        try (client) {
            for (int n; (n = client.getInputStream().read(buffer)) != -1;) {
                response.write(buffer, 0, n);
            }
        } catch (SocketTimeoutException e) {
            throw e;
        } catch (IOException e) {
            // The checker drops clients that don't read when memory runs low.
        }
        return new String(response.toByteArray(), StandardCharsets.UTF_8);
    }

    private static CompletableFuture<String> post(String document) {
        return CLIENT.sendAsync(
                HttpRequest.newBuilder(checker).header("Content-Type",
                        "text/html; charset=utf-8").POST(
                                HttpRequest.BodyPublishers.ofString(
                                        document)).build(),
                HttpResponse.BodyHandlers.ofString()).thenApply(
                        response -> response.statusCode() + " "
                                + response.body());
    }

    private static void expect(String name, String response,
            boolean isStopped) {
        report(name, response, response.startsWith("200 ")
                && response.contains(STOPPED) == isStopped);
    }

    private static void report(String name, String response,
            boolean isExpected) {
        if (isExpected && !response.contains("Oops")
                && !response.contains(RAN_OUT)) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + " (" + response.substring(0,
                    Math.min(500, response.length())) + ")");
        }
    }
}
