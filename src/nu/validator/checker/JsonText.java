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

package nu.validator.checker;

import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;

import jakarta.json.Json;
import jakarta.json.JsonException;
import jakarta.json.JsonReader;
import jakarta.json.stream.JsonParser;

import nu.validator.io.RequestLimit;

public final class JsonText {

    private static final int MAX_NESTING = 500;

    private static final int MAX_NUMBER_LENGTH = 1000;

    /**
     * The text wasn't read, but it can still be valid JSON.
     */
    public static final class LimitException extends JsonException {

        private static final long serialVersionUID = 1L;

        LimitException(String message) {
            super(message);
        }
    }

    private JsonText() {
    }

    /**
     * Creates a reader for JSON text that's not nested too deeply, and has no
     * very long numbers. The reader is recursive, and the time that it takes to
     * read a number grows with the square of its length.
     */
    public static JsonReader createReader(String text) {
        int nesting = 0;
        try (JsonParser parser = Json.createParser(limitedReader(text))) {
            while (parser.hasNext()) {
                switch (parser.next()) {
                    case START_ARRAY:
                    case START_OBJECT:
                        nesting++;
                        break;
                    case END_ARRAY:
                    case END_OBJECT:
                        nesting--;
                        break;
                    case VALUE_NUMBER:
                        if (parser.getString().length() > MAX_NUMBER_LENGTH) {
                            throw new LimitException("It has a number of more than "
                                    + MAX_NUMBER_LENGTH + " characters.");
                        }
                        break;
                    default:
                        break;
                }
                if (nesting > MAX_NESTING) {
                    throw new LimitException("It's nested more than "
                            + MAX_NESTING + " levels deep.");
                }
            }
        }
        return Json.createReader(limitedReader(text));
    }

    private static Reader limitedReader(String text) {
        return new StringReader(text) {
            @Override
            public int read(char[] buffer, int offset, int length)
                    throws IOException {
                RequestLimit.check();
                return super.read(buffer, offset, length);
            }
        };
    }
}
