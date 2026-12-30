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

package nu.validator.messages;

import java.util.concurrent.TimeUnit;

import com.google.re2j.Pattern;
import com.google.re2j.PatternSyntaxException;

/**
 * A message filter whose regular expression comes from a request. It uses RE2 because java.util.regex can take
 * exponential time to match a hostile pattern. It also limits the total time spent matching, since a long pattern
 * and many messages still add up.
 */
public class RequestMessageFilter {

    private static final long MAX_NANOS = TimeUnit.SECONDS.toNanos(5);

    private static class OutOfTimeException extends RuntimeException {
        OutOfTimeException() {
            super(null, null, false, false);
        }
    }

    private static class TimedCharSequence implements CharSequence {

        private final CharSequence chars;

        private final long deadline;

        TimedCharSequence(CharSequence chars, long deadline) {
            this.chars = chars;
            this.deadline = deadline;
        }

        @Override
        public char charAt(int index) {
            if (System.nanoTime() - deadline > 0) {
                throw new OutOfTimeException();
            }
            return chars.charAt(index);
        }

        @Override
        public int length() {
            return chars.length();
        }

        @Override
        public CharSequence subSequence(int start, int end) {
            return new TimedCharSequence(chars.subSequence(start, end),
                    deadline);
        }

        @Override
        public String toString() {
            return chars.toString();
        }
    }

    private final Pattern pattern;

    private long nanosLeft = MAX_NANOS;

    /**
     * @throws IllegalArgumentException if the regular expression isn't one that RE2 supports
     */
    public RequestMessageFilter(String regex) {
        try {
            pattern = Pattern.compile(regex);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException(e.getDescription(), e);
        } catch (StackOverflowError e) {
            throw new IllegalArgumentException("nested too deeply", e);
        }
    }

    /**
     * Checks whether a message matches. Once the filter has proven too complex, no message does.
     */
    public boolean matches(String message) {
        if (isTooComplex()) {
            return false;
        }
        long start = System.nanoTime();
        try {
            return pattern.matcher(
                    new TimedCharSequence(message, start + nanosLeft)).matches();
        } catch (OutOfTimeException e) {
            return false;
        } catch (StackOverflowError e) {
            nanosLeft = 0;
            return false;
        } finally {
            nanosLeft -= System.nanoTime() - start;
        }
    }

    /**
     * Checks whether matching has used up its time, or the stack.
     */
    public boolean isTooComplex() {
        return nanosLeft <= 0;
    }
}
