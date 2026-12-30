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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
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
        // The HTML parser repeats the unclosed element in each paragraph.
        String large = start + "<b aria-activedescendant=\""
                + "a ".repeat(100000) + "\">x</p>" + "<p>x</p>".repeat(3000);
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
        StringBuilder unread = new StringBuilder(start
                + "<b aria-activedescendant=\"" + "a ".repeat(8000) + "\">x</p>");
        for (int i = 0; i < 200; i++) {
            String name = "z" + i + "y".repeat(3000);
            unread.append("<p><" + name + ">x</" + name + "></p>");
        }
        List<Socket> clients = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            clients.add(postWithoutReading(port, unread.toString()));
        }
        for (int i = 0; i < 20; i++) {
            expect("small while clients don't read",
                    post(small).get(300, TimeUnit.SECONDS), false);
            Thread.sleep(250);
        }
        for (Socket client : clients) {
            client.close();
        }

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
                + "User-Agent: a\r\nContent-Type: text/html; charset=utf-8\r\n"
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
        if (response.startsWith("200 ")
                && response.contains(STOPPED) == isStopped
                && !response.contains("Oops")) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + " (" + response.substring(0,
                    Math.min(500, response.length())) + ")");
        }
    }
}
