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

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import nu.validator.io.RequestLimit;

/**
 * Tests that a request ends when its time is up, whatever it spends the time
 * on.
 */
public class RequestLimitTest {

    private static final int LIMIT_MILLIS = 300;

    // Far more than the limit, so that a busy machine doesn't fail the test
    private static final int MAX_MILLIS = 15000;

    private static final String STOPPED = "Checking took longer than the limit"
            + " of 0.3 seconds, and was stopped.";

    private static final HttpClient CLIENT = HttpClient.newHttpClient();

    // Path -> how the connection for it ended
    private static final BlockingQueue<String> CLOSED = new LinkedBlockingQueue<>();

    private static final Map<String, String> DOCUMENTS = documents(
            "/lines", "<!DOCTYPE html>" + "\n".repeat(600000),
            "/attributes", "<!DOCTYPE html><p " + numbered("a", "=\"\" "),
            "/xml-attributes", "<p xmlns=\"http://www.w3.org/1999/xhtml\" "
                    + numbered("a", "=\"\" ") + "/>",
            "/elements", "<html xmlns=\"http://www.w3.org/1999/xhtml\">"
                    + numbered("<e", "/>") + "</html>",
            "/css", "a{color:x} @media print{b{color:red}} ".repeat(50000),
            "/media", "<!DOCTYPE html><link rel=stylesheet href=a media='"
                    + "print,".repeat(300000) + "all'>",
            "/slow", "<!DOCTYPE html>", "/slow-filter", "a", "/silent", "",
            "/ok", "<!DOCTYPE html><html lang=en><title>t</title>");

    private static int checkerPort;

    private static String base;

    private static int passed = 0;

    private static int failed = 0;

    public static void main(String[] args) throws Exception {
        // Otherwise, the threads of the service would keep this running.
        Thread.currentThread().setUncaughtExceptionHandler((thread, e) -> {
            e.printStackTrace();
            System.exit(1);
        });
        try (ServerSocket socket = new ServerSocket(0)) {
            checkerPort = socket.getLocalPort();
        }
        System.setProperty("nu.validator.servlet.bind-address", "127.0.0.1");
        System.setProperty("nu.validator.servlet.allow-forbidden-hosts",
                "true");
        System.setProperty("nu.validator.servlet.check-timeout",
                Integer.toString(LIMIT_MILLIS));
        base = "http://127.0.0.1:" + startDocumentServer().getLocalPort();
        startChecker();

        // Everything but the message about the time, so that the limit on the
        // number of messages doesn't end the check first.
        String filter = "&filterpattern=[^C].*|C[^h].*";
        expectStopped("many attributes", "/?out=gnu&doc=" + base
                + "/attributes" + filter);
        expectStopped("many attributes in XML", "/?out=gnu&doc=" + base
                + "/xml-attributes" + filter);
        expectStopped("many unknown elements", "/?out=gnu&doc=" + base
                + "/elements" + filter);
        expectStopped("long style sheet", "/?out=gnu&css=yes&doc=" + base
                + "/css" + filter);
        expectStopped("one long attribute value", "/?out=gnu&doc=" + base
                + "/media" + filter);
        expectStopped("document that never ends", "/?out=gnu&doc=" + base
                + "/slow");
        expectClosed("/slow");
        expectStopped("server that never responds", "/?out=gnu&doc=" + base
                + "/silent");
        expectClosed("/silent");
        expectStopped("filter file that never ends", "/?out=gnu&doc=" + base
                + "/ok&filterurl=" + base + "/slow-filter");
        expectClosed("/slow-filter");
        expectStopped("parse tree of many attributes", "/parsetree/?doc="
                + base + "/attributes");
        expectStoppedUpload("slow document", "text/html", "<p>");
        expectStoppedUpload("slow form", "multipart/form-data; boundary=b",
                "--b\r\nContent-Disposition: form-data; name=\"a\"\r\n\r\n");
        expectStoppedUpload("stalled document", "text/html", null);
        expectStoppedUpload("stalled form", "multipart/form-data; boundary=b",
                null);
        // On a busy machine, the time for checking can be up before there's
        // enough output to keep the checker waiting.
        for (int i = 1; i <= 5 && !isDownloadStopped(i == 5); i++) {
        }
        for (int i = 1; i <= 5 && !isReleased(i == 5); i++) {
        }
        expectTimerStops();

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }

    private static boolean isTimerRunning() {
        return Thread.getAllStackTraces().keySet().stream().anyMatch(
                thread -> thread.getName().equals("vnu-request-limit"));
    }

    private static void expectTimerStops() throws Exception {
        RequestLimit.start(LIMIT_MILLIS);
        boolean wasRunning = isTimerRunning();
        RequestLimit.clear();
        for (int i = 0; i < 300 && isTimerRunning(); i++) {
            Thread.sleep(100);
        }
        boolean isStopped = !isTimerRunning();
        RequestLimit.start(LIMIT_MILLIS);
        boolean isRestarted = isTimerRunning();
        RequestLimit.clear();
        if (wasRunning && isStopped && isRestarted) {
            passed++;
            System.out.println("PASS: timer stops when there are no requests");
        } else {
            failed++;
            System.out.println("FAIL: timer stops when there are no requests ("
                    + wasRunning + ", " + isStopped + ", " + isRestarted + ")");
        }
    }

    private static Map<String, String> documents(String... pathsAndDocuments) {
        Map<String, String> documents = new HashMap<>();
        for (int i = 0; i < pathsAndDocuments.length; i += 2) {
            documents.put(pathsAndDocuments[i], pathsAndDocuments[i + 1]);
        }
        return documents;
    }

    private static String numbered(String before, String after) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; sb.length() < 2000000; i++) {
            sb.append(before).append(i).append(after);
        }
        return sb.toString();
    }

    private static void startChecker() throws Exception {
        Thread thread = new Thread(() -> {
            try {
                // By name, since the war is compiled without the classes that Main needs
                Class.forName("nu.validator.servlet.Main").getMethod("main",
                        String[].class).invoke(null, (Object) new String[] {
                                Integer.toString(checkerPort) });
            } catch (Exception e) {
                e.printStackTrace();
            }
        });
        thread.setDaemon(true);
        thread.start();
        for (int i = 0; i < 600; i++) {
            try (Socket socket = new Socket("127.0.0.1", checkerPort)) {
                return;
            } catch (IOException e) {
                Thread.sleep(100);
            }
        }
        throw new IOException("The checker didn't start.");
    }

    private static void expectStopped(String name, String pathAndQuery)
            throws Exception {
        long start = System.nanoTime();
        String body = CLIENT.sendAsync(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                        + checkerPort + pathAndQuery.replace("|", "%7C")
                                .replace("^", "%5E").replace("[", "%5B")
                                .replace("]", "%5D"))).build(),
                HttpResponse.BodyHandlers.ofString()).get(60,
                        TimeUnit.SECONDS).body();
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        expect(name + ", " + millis + " ms",
                millis < MAX_MILLIS && body.contains(STOPPED),
                body.substring(Math.max(0, body.length() - 500)));
    }

    private static Socket connect(String request) throws IOException {
        Socket socket = new Socket("127.0.0.1", checkerPort);
        socket.setSoTimeout(MAX_MILLIS);
        socket.getOutputStream().write(
                request.getBytes(StandardCharsets.ISO_8859_1));
        return socket;
    }

    private static void expectStoppedUpload(String name, String type,
            String start) throws Exception {
        for (int i = 1; i <= 5
                && !isUploadStopped(name, type, start, i == 5); i++) {
        }
    }

    private static boolean isUploadStopped(String name, String type,
            String start, boolean isLastTry) throws Exception {
        boolean isResponseLost = false;
        long startTime = System.nanoTime();
        try (Socket socket = connect("POST /?out=gnu HTTP/1.1\r\nHost: a\r\n"
                + "User-Agent: a\r\n"
                + "Content-Type: " + type + "\r\nContent-Length: 100000\r\n\r\n"
                + (start == null ? "" : start))) {
            Thread sender = new Thread(() -> {
                try {
                    while (true) {
                        Thread.sleep(50);
                        socket.getOutputStream().write('a');
                    }
                } catch (IOException | InterruptedException e) {
                    // The checker closed the connection.
                }
            });
            sender.setDaemon(true);
            if (start != null) {
                sender.start();
            }
            StringBuilder response = new StringBuilder();
            int c;
            try {
                while (response.indexOf(STOPPED) == -1
                        && (c = socket.getInputStream().read()) != -1) {
                    response.append((char) c);
                    sender.interrupt();
                }
            } catch (SocketTimeoutException e) {
                response.append(e);
            } catch (IOException e) {
                // On Windows, sending to a connection that the checker closed
                // loses what wasn't read yet.
                isResponseLost = start != null && System.getProperty(
                        "os.name").startsWith("Windows");
                response.append(e);
            }
            long millis = TimeUnit.NANOSECONDS.toMillis(
                    System.nanoTime() - startTime);
            if (isResponseLost && millis < MAX_MILLIS && !isLastTry) {
                return false;
            }
            expect(name + ", " + millis + " ms",
                    millis < MAX_MILLIS && response.indexOf(STOPPED) != -1,
                    response.toString());
            return true;
        }
    }

    private static boolean isDownloadStopped(boolean isLastTry)
            throws Exception {
        String end = "";
        long start = System.nanoTime();
        try (Socket socket = new Socket()) {
            socket.setReceiveBufferSize(4096);
            socket.connect(new InetSocketAddress("127.0.0.1", checkerPort));
            socket.setSoTimeout(MAX_MILLIS);
            socket.getOutputStream().write(("GET /?showsource=yes&doc=" + base
                    + "/lines HTTP/1.1\r\nHost: a\r\nUser-Agent: a\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
            byte[] buffer = new byte[16384];
            int length;
            while ((length = socket.getInputStream().read(buffer)) != -1
                    && System.nanoTime() - start < MAX_MILLIS * 3000000L) {
                end += new String(buffer, 0, length,
                        StandardCharsets.ISO_8859_1);
                end = end.substring(Math.max(0, end.length() - 100));
                Thread.sleep(50);
            }
        } catch (SocketTimeoutException e) {
            end = e.toString();
        } catch (IOException e) {
            // The checker closed the connection.
        }
        long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        // That's what marks a response as complete.
        boolean complete = end.endsWith("0\r\n\r\n");
        boolean ok = millis < 2 * MAX_MILLIS && !complete && !end.isEmpty()
                && !end.contains("Exception");
        if (ok || isLastTry) {
            expect("client that reads slowly, " + millis + " ms", ok, end);
        }
        return ok;
    }

    private static boolean isServing() {
        for (StackTraceElement[] stack : Thread.getAllStackTraces().values()) {
            for (StackTraceElement frame : stack) {
                if (frame.getClassName().endsWith(".RequestLimitFilter")) {
                    return true;
                }
            }
        }
        return false;
    }

    // Each byte that such a client reads restarts the idle timeout.
    private static boolean isReleased(boolean isLastTry) throws Exception {
        long start = System.nanoTime();
        long millis = 0;
        try (Socket socket = new Socket()) {
            socket.setReceiveBufferSize(4096);
            socket.connect(new InetSocketAddress("127.0.0.1", checkerPort));
            socket.setSoTimeout(MAX_MILLIS);
            socket.getOutputStream().write(("GET /?showsource=yes&doc=" + base
                    + "/lines HTTP/1.1\r\nHost: a\r\nUser-Agent: a\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
            socket.getInputStream().read();
            boolean wasServing = isServing();
            while (isServing() && millis < 2 * MAX_MILLIS) {
                socket.getInputStream().read();
                Thread.sleep(50);
                millis = TimeUnit.NANOSECONDS.toMillis(
                        System.nanoTime() - start);
            }
            boolean ok = wasServing && !isServing();
            if (ok || isLastTry) {
                expect("client that reads single bytes, " + millis + " ms", ok,
                        "still sending");
            }
            return ok;
        }
    }

    private static void expectClosed(String path) throws Exception {
        String closed;
        do {
            closed = CLOSED.poll(MAX_MILLIS, TimeUnit.MILLISECONDS);
        } while (closed != null && !path.equals(closed));
        expect("connection closed for " + path, closed != null, "still open");
    }

    private static void expect(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + " (" + detail + ")");
        }
    }

    private static ServerSocket startDocumentServer() throws IOException {
        ServerSocket server = new ServerSocket(0, 50,
                InetAddress.getByName("127.0.0.1"));
        Thread thread = new Thread(() -> {
            while (true) {
                try {
                    Socket socket = server.accept();
                    Thread handler = new Thread(() -> respond(socket));
                    handler.setDaemon(true);
                    handler.start();
                } catch (IOException e) {
                    return;
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return server;
    }

    private static void respond(Socket socket) {
        String path = "";
        try (socket) {
            BufferedReader reader = new BufferedReader(new InputStreamReader(
                    socket.getInputStream(), StandardCharsets.ISO_8859_1));
            path = reader.readLine().split(" ")[1];
            String line;
            while ((line = reader.readLine()) != null && !line.isEmpty()) {
                // Skip the request headers.
            }
            if ("/silent".equals(path)) {
                reader.read();
                CLOSED.add(path);
                return;
            }
            String type = path.startsWith("/css") ? "text/css"
                    : path.startsWith("/xml") || path.startsWith("/elements")
                            ? "application/xhtml+xml"
                            : "text/html; charset=utf-8";
            OutputStream out = socket.getOutputStream();
            out.write(("HTTP/1.1 200 OK\r\nContent-Type: " + type
                    + "\r\nConnection: close\r\n\r\n" + DOCUMENTS.get(path))
                            .getBytes(StandardCharsets.UTF_8));
            out.flush();
            while (path.startsWith("/slow")) {
                Thread.sleep(100);
                out.write(' ');
                out.flush();
            }
        } catch (IOException e) {
            if (path.startsWith("/slow") || path.startsWith("/silent")) {
                CLOSED.add(path);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
