/*
 * Copyright (c) 2009 Mozilla Foundation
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

package nu.validator.datatype;

import nu.validator.io.RequestLimit;
import nu.validator.vendor.relaxng.datatype.DatatypeException;

import java.util.HashSet;
import java.util.Set;
import java.util.StringTokenizer;
import java.util.TreeSet;

public final class KeyLabelList extends AbstractDatatype {

    /**
     * The singleton instance.
     */
    public static final KeyLabelList THE_INSTANCE = new KeyLabelList();

    private KeyLabelList() {
        super();
    }

    @Override
      public void checkValid(CharSequence literal) throws DatatypeException {
        Set<String> labels = new TreeSet<>();
        Set<String> duplicates = new HashSet<>();
        StringTokenizer tokenizer = new StringTokenizer(literal.toString(),
            " \t\n\u000B\f\r");
        while (tokenizer.hasMoreTokens()) {
          RequestLimit.check();
          String label = tokenizer.nextToken();
          if (!labels.add(label)) {
            duplicates.add(label);
          }
        }
        for (String label : labels) {
          if (label.length() == 2) {
            char[] chars = label.toCharArray();
            if (!(Character.isHighSurrogate(chars[0])
                  && Character.isLowSurrogate(chars[1]))) {
              throw newDatatypeException(
                  "Key label has multiple characters. Each key label must be a single character.");
            }
          }
          if (label.length() > 2) {
            throw newDatatypeException(
                "Key label has multiple characters. Each key label must be a single character.");
          }
          if (duplicates.contains(label)) {
            throw newDatatypeException(
                "Duplicate key label. Each key label must be unique.");
          }
        }
      }

    @Override
    public String getName() {
        return "key label list";
    }

}
