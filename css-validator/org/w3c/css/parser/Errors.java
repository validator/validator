//
// $Id$
// From Philippe Le Hegaret (Philippe.Le_Hegaret@sophia.inria.fr)
//
// (c) COPYRIGHT MIT and INRIA, 1997.
// Please first read the full copyright statement in file COPYRIGHT.html

package org.w3c.css.parser;

import java.util.ArrayList;

/**
 * Controls all errors in the validator
 *
 * @version $Revision$
 */
public final class Errors {

    /**
     * The largest number of errors to store.
     */
    public static final int MAX_ERRORS = 10000;

    private ArrayList<CssError> errorData = new ArrayList<CssError>();

    private int omittedCount = 0;

    /**
     * Add an error, or only count it if there are MAX_ERRORS already.
     *
     * @param error The new error.
     */
    public final void addError(CssError error) {
        if (errorData.size() < MAX_ERRORS) {
            errorData.add(error);
        } else {
            omittedCount++;
        }
    }

    /**
     * Add errors.
     *
     * @param errors All errors
     */
    public final void addErrors(Errors errors) {
        for (CssError error : errors.errorData) {
            addError(error);
        }
        omittedCount += errors.omittedCount;
    }

    /**
     * Get the number of errors that were counted but not stored.
     */
    public final int getOmittedCount() {
        return omittedCount;
    }

    /**
     * Get the number of errors.
     */
    public final int getErrorCount() {
        return errorData.size();
    }

    /**
     * Get an array with all errors.
     */
    public final CssError[] getErrors() {
        CssError out[] = new CssError[errorData.size()];
        errorData.toArray(out);
        return out;
    }

    /**
     * Get an error with an index.
     *
     * @param index the error index.
     */
    public final CssError getErrorAt(int index) {
        return errorData.get(index);
    }

}
