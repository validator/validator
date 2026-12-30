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

package nu.validator.messages.test;

import nu.validator.messages.RequestMessageFilter;

/**
 * Tests that a message filter from a request matches as documented, and that a hostile one can't use much time.
 */
public class RequestMessageFilterTest {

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

    private static void expectRejected(String name, String regex) {
        try {
            new RequestMessageFilter(regex);
            expect(name, false, "not rejected");
        } catch (IllegalArgumentException e) {
            expect(name, true, "");
        }
    }

    private static void expectFast(String name, String regex, String message) {
        long start = System.nanoTime();
        boolean matched = new RequestMessageFilter(regex).matches(message);
        long millis = (System.nanoTime() - start) / 1000000;
        expect(name, !matched && millis < 10000,
                "matched: " + matched + ", ms: " + millis);
    }

    public static void main(String[] args) {
        RequestMessageFilter filter = new RequestMessageFilter(
                ".*Unicode Normalization.*|Stray end tag .*");
        expect("matches the first alternative",
                filter.matches("Not in Unicode Normalization Form C."), "");
        expect("matches the second alternative",
                filter.matches("Stray end tag \u201cp\u201d."), "");
        expect("doesn't match part of a message",
                !filter.matches("A Stray end tag"), "");

        expectRejected("unbalanced parenthesis", "(");
        expectRejected("lookahead", "(?!x).*");
        expectRejected("huge repetition", "(((a{1000}){1000}){1000})");
        expectRejected("deep nesting",
                "(".repeat(30000) + "a" + ")".repeat(30000));

        expectFast("backtracking over characters", "(.*a){25}x",
                "a".repeat(200) + "!");
        expectFast("backtracking without reading characters",
                ".*" + "(?:$|$)".repeat(60) + "x", "a".repeat(200));

        RequestMessageFilter slow = new RequestMessageFilter(
                "(?:a?){400}x");
        String message = "a".repeat(20000);
        long start = System.nanoTime();
        long millis = 0;
        while (!slow.isTooComplex() && millis < 10000) {
            slow.matches(message);
            millis = (System.nanoTime() - start) / 1000000;
        }
        expect("total time is limited", slow.isTooComplex() && millis < 10000,
                "ms: " + millis);

        RequestMessageFilter deep = new RequestMessageFilter(
                "(?:a?){1000}".repeat(60) + "x");
        expect("too deep for the stack",
                !deep.matches(message) && deep.isTooComplex(), "");

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }
}
