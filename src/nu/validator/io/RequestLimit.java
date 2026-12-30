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

package nu.validator.io;

import java.io.FilterInputStream;
import java.io.FilterReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.lang.management.ThreadMXBean;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import nu.validator.vendor.thaiopensource.util.WorkMonitor;

/**
 * Limits the time that the current thread may take for one request. And when
 * memory runs low, pauses all requests at their next check, and stops the one
 * that has allocated the most, until there's enough memory again. A thread that
 * waits for one of the streams below is interrupted when the time is up. But
 * Java has no way to stop a thread that's working, so code whose work can grow
 * faster than the document has to call {@link #check()} as it goes. In a thread
 * that has no limit, as in the command-line checker, this does nothing.
 */
public final class RequestLimit {

    private static final ThreadLocal<RequestLimit> CURRENT = new ThreadLocal<>();

    private static final long MIN_OUTPUT_MILLIS = 10000;

    private static final long MEMORY_CHECK_MILLIS = 10;

    private static final long COLLECTION_MILLIS = 500;

    private static final double MAX_MEMORY_USE = 0.8;

    private static final long STOP_MILLIS = 5000;

    private static final long STOP_OUTPUT_MILLIS = 1000;

    private static final ScheduledThreadPoolExecutor TIMER = createTimer();

    private static Future<?> memoryChecks = null;

    private static final Set<RequestLimit> ACTIVE = ConcurrentHashMap.newKeySet();

    private static final MemoryPoolMXBean OLD_GENERATION = findOldGeneration();

    private static final Object MEMORY = new Object();

    private static volatile boolean isMemoryLow = false;

    private static double usedAfterCollection = 0;

    private static long nextCollection;

    private static RequestLimit lastStopped = null;

    private static long stopDeadline;

    static {
        WorkMonitor.setCheck(RequestLimit::check);
    }

    private final long limitMillis;

    private final long start = System.nanoTime();

    private final Thread thread = Thread.currentThread();

    private final Future<?> timer;

    private Future<?> outputTimer;

    private boolean isOutputTimeUp = false;

    private boolean isWriting = false;

    private boolean isReading = false;

    private boolean wasInterrupted = false;

    private final long allocatedAtStart = allocatedBytes(thread);

    private volatile boolean isOutOfMemory = false;

    private RequestLimit(long limitMillis) {
        this.limitMillis = limitMillis;
        this.timer = TIMER.schedule(this::endChecking, limitMillis,
                TimeUnit.MILLISECONDS);
    }

    // The thread ends when there are no requests. Otherwise, it would keep a web
    // application in memory after it's removed.
    private static ScheduledThreadPoolExecutor createTimer() {
        ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
                task -> {
                    Thread thread = new Thread(task, "vnu-request-limit");
                    thread.setDaemon(true);
                    return thread;
                });
        timer.setRemoveOnCancelPolicy(true);
        timer.setKeepAliveTime(1, TimeUnit.SECONDS);
        timer.allowCoreThreadTimeOut(true);
        return timer;
    }

    private static synchronized void startMemoryChecks() {
        if (memoryChecks == null) {
            memoryChecks = TIMER.scheduleWithFixedDelay(
                    RequestLimit::checkMemory, MEMORY_CHECK_MILLIS,
                    MEMORY_CHECK_MILLIS, TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized void stopMemoryChecks() {
        if (ACTIVE.isEmpty()) {
            memoryChecks.cancel(false);
            memoryChecks = null;
            isMemoryLow = false;
        }
    }

    private static MemoryPoolMXBean findOldGeneration() {
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            // The pools for new objects don't support this threshold.
            if (pool.getType() == MemoryType.HEAP
                    && pool.isUsageThresholdSupported()
                    && pool.getCollectionUsage() != null) {
                return pool;
            }
        }
        return null;
    }

    private static long allocatedBytes(Thread thread) {
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        return threads instanceof com.sun.management.ThreadMXBean
                ? ((com.sun.management.ThreadMXBean) threads)
                        .getThreadAllocatedBytes(thread.getId())
                : 0;
    }

    private static double usedShare(MemoryUsage usage) {
        return (double) usage.getUsed() / (usage.getMax() > 0 ? usage.getMax()
                : Runtime.getRuntime().maxMemory());
    }

    private static void checkMemory() {
        try {
            if (ACTIVE.isEmpty()) {
                stopMemoryChecks();
            } else if (OLD_GENERATION != null) {
                limitMemory();
            }
        } catch (OutOfMemoryError e) {
            // The timer never again runs a task that throws.
        }
    }

    private static void limitMemory() {
        if (isMemoryLow) {
            if (lastStopped != null && !ACTIVE.contains(lastStopped)) {
                lastStopped = null;
            } else if (System.nanoTime() - nextCollection < 0) {
                return;
            }
        } else {
            double used = usedShare(OLD_GENERATION.getUsage());
            if (used < MAX_MEMORY_USE) {
                usedAfterCollection = 0;
                return;
            }
            // If the last collection freed little, wait until half of what was
            // free after it is used. Otherwise, there'd be one after another.
            if (used < (1 + usedAfterCollection) / 2) {
                return;
            }
            // Without this pause, the others could use up the rest of the
            // memory before the largest request stops.
            isMemoryLow = true;
        }
        // The memory in use can include garbage, so this finds out how much is
        // really needed.
        long start = System.nanoTime();
        System.gc();
        long end = System.nanoTime();
        nextCollection = end + Math.max(5 * (end - start),
                TimeUnit.MILLISECONDS.toNanos(COLLECTION_MILLIS));
        usedAfterCollection = usedShare(OLD_GENERATION.getCollectionUsage());
        if (usedAfterCollection >= MAX_MEMORY_USE) {
            stopLargestRequest();
        } else {
            isMemoryLow = false;
        }
        synchronized (MEMORY) {
            MEMORY.notifyAll();
        }
    }

    private static void stopLargestRequest() {
        long now = System.nanoTime();
        // Give the last one time to reach a check, and to free its memory.
        if (lastStopped != null && ACTIVE.contains(lastStopped)) {
            if (now - stopDeadline < 0) {
                return;
            }
            if (lastStopped.endWriting()) {
                stopDeadline = now
                        + TimeUnit.MILLISECONDS.toNanos(STOP_OUTPUT_MILLIS);
                return;
            }
        }
        RequestLimit largest = null;
        long mostAllocated = -1;
        for (RequestLimit limit : ACTIVE) {
            long allocated = allocatedBytes(limit.thread)
                    - limit.allocatedAtStart;
            if (!limit.isOutOfMemory && allocated > mostAllocated) {
                largest = limit;
                mostAllocated = allocated;
            }
        }
        if (largest != null) {
            largest.stopForMemory();
            lastStopped = largest;
            stopDeadline = now + TimeUnit.MILLISECONDS.toNanos(STOP_MILLIS);
        }
    }

    private synchronized void stopForMemory() {
        isOutOfMemory = true;
        if (isReading) {
            interrupt();
        }
    }

    // Returns false if the thread isn't waiting for the client to receive
    // output, or if this was already called.
    private synchronized boolean endWriting() {
        if (!isWriting || isOutputTimeUp) {
            return false;
        }
        endOutput();
        return true;
    }

    private void waitForMemory() {
        synchronized (MEMORY) {
            while (isMemoryLow && !isOutOfMemory
                    && elapsedMillis() < limitMillis) {
                try {
                    MEMORY.wait(COLLECTION_MILLIS);
                } catch (InterruptedException e) {
                    thread.interrupt();
                    return;
                }
            }
        }
    }

    private synchronized void endChecking() {
        if (isWriting) {
            startOutputTimer();
        } else if (isReading) {
            interrupt();
        }
    }

    // Only a thread that waits for the client or for another server may be
    // interrupted. Anywhere else, that could break something that requests
    // share, such as the HTTP client while it starts.
    private void interrupt() {
        wasInterrupted = true;
        thread.interrupt();
    }

    private void clearInterrupt() {
        if (wasInterrupted) {
            wasInterrupted = false;
            Thread.interrupted();
        }
    }

    private void startOutputTimer() {
        if (outputTimer == null) {
            outputTimer = TIMER.schedule(this::endOutput,
                    Math.max(limitMillis, MIN_OUTPUT_MILLIS),
                    TimeUnit.MILLISECONDS);
        }
    }

    private synchronized void endOutput() {
        isOutputTimeUp = true;
        if (isWriting) {
            interrupt();
        }
    }

    private synchronized void startWriting() throws IOException {
        if (isOutputTimeUp) {
            throw new IOException("Sending the results took too long.");
        }
        isWriting = true;
        if (elapsedMillis() >= limitMillis) {
            startOutputTimer();
        }
    }

    private synchronized void finishWriting() {
        isWriting = false;
        clearInterrupt();
    }

    private synchronized void startReading() {
        // The timer needs this lock, so don't wait for memory here.
        throwIfStopped();
        isReading = true;
    }

    private synchronized void finishReading() {
        isReading = false;
        clearInterrupt();
    }

    private synchronized void finish() {
        timer.cancel(false);
        if (outputTimer != null) {
            outputTimer.cancel(false);
        }
    }

    /**
     * Starts the time for the current thread.
     */
    public static void start(long limitMillis) {
        RequestLimit limit = new RequestLimit(limitMillis);
        ACTIVE.add(limit);
        startMemoryChecks();
        CURRENT.set(limit);
    }

    /**
     * Removes the limit of the current thread.
     */
    public static void clear() {
        RequestLimit limit = CURRENT.get();
        if (limit != null) {
            limit.finish();
            ACTIVE.remove(limit);
            CURRENT.remove();
        }
    }

    /**
     * Returns the time left, but at least one millisecond, and no more than
     * the given time.
     */
    public static long remainingMillis(long maxMillis) {
        RequestLimit limit = CURRENT.get();
        return limit == null ? maxMillis
                : Math.min(maxMillis, Math.max(1,
                        limit.limitMillis - limit.elapsedMillis()));
    }

    public static boolean isSet() {
        return CURRENT.get() != null;
    }

    public static void check() {
        RequestLimit limit = CURRENT.get();
        if (limit == null) {
            return;
        }
        if (isMemoryLow) {
            limit.waitForMemory();
        }
        limit.throwIfStopped();
    }

    private void throwIfStopped() {
        if (isOutOfMemory) {
            throw new RequestLimitException(
                    "Checking needed too much memory, and was stopped.");
        }
        if (elapsedMillis() >= limitMillis) {
            throw new RequestLimitException(
                    "Checking took longer than the limit of "
                            + limitMillis / 1000.0
                            + " seconds, and was stopped.");
        }
    }

    /**
     * Something that can wait for the client to receive output.
     */
    public interface Output {
        void run() throws IOException;
    }

    /**
     * Runs the given output. When the time for checking is up, output may go
     * on for as long again, or for ten seconds if that's longer. That leaves
     * time to send the messages after checking was stopped.
     */
    public static void write(Output output) throws IOException {
        RequestLimit limit = CURRENT.get();
        if (limit == null) {
            output.run();
            return;
        }
        limit.startWriting();
        try {
            output.run();
        } finally {
            limit.finishWriting();
        }
    }

    private long elapsedMillis() {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private interface Input {
        int read() throws IOException;
    }

    private static int read(Input input) throws IOException {
        RequestLimit limit = CURRENT.get();
        if (limit == null) {
            return input.read();
        }
        try {
            check();
            limit.startReading();
            try {
                return input.read();
            } catch (IOException e) {
                check();
                throw e;
            } finally {
                limit.finishReading();
            }
        } catch (RequestLimitException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    /**
     * Returns a stream whose reads fail once the time is up.
     */
    public static InputStream limit(InputStream stream) {
        return new FilterInputStream(stream) {
            @Override
            public int read() throws IOException {
                return RequestLimit.read(() -> in.read());
            }

            @Override
            public int read(byte[] b, int off, int len) throws IOException {
                return RequestLimit.read(() -> in.read(b, off, len));
            }
        };
    }

    /**
     * Returns a reader whose reads fail once the time is up.
     */
    public static Reader limit(Reader reader) {
        return new FilterReader(reader) {
            @Override
            public int read() throws IOException {
                return RequestLimit.read(() -> in.read());
            }

            @Override
            public int read(char[] buf, int off, int len) throws IOException {
                return RequestLimit.read(() -> in.read(buf, off, len));
            }
        };
    }
}
