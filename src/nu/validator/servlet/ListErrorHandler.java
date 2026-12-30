/*
 * Copyright (c) 2007 Henri Sivonen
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

package nu.validator.servlet;

import java.util.LinkedList;

import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

import nu.validator.io.RequestLimit;

public class ListErrorHandler implements ErrorHandler {

    private static final int MAX_ERRORS = 10000;

    private boolean fatal = false;
    
    private LinkedList<String> errors = new LinkedList<>();
    
    @Override
    public void error(SAXParseException spe) throws SAXException {
        RequestLimit.check();
        // The HTML parser repeats unclosed formatting elements in each element
        // that follows, with an error for each one. So this also limits the
        // size of the tree.
        if (errors.size() == MAX_ERRORS) {
            throw new SAXException("Too many errors.");
        }
        errors.add(Integer.toString(spe.getColumnNumber()) + ": "
                + spe.getMessage());
    }

    @Override
    public void fatalError(SAXParseException arg0) throws SAXException {
        fatal = true;
    }

    @Override
    public void warning(SAXParseException arg0) throws SAXException {
    }

    /**
     * Returns the errors.
     * 
     * @return the errors
     */
    public LinkedList<String> getErrors() {
        return errors;
    }

    /**
     * Returns the fatal.
     * 
     * @return the fatal
     */
    public boolean isFatal() {
        return fatal;
    }

}
