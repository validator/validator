package org.w3c.css.parser.analyzer;

/**
 * Thrown to stop the parser at brackets or blocks that are nested too deeply.
 * The parser is recursive, so otherwise, they would overflow the stack.
 */
public class NestingException extends RuntimeException {

    static final int MAX_NESTING = 500;

    NestingException() {
        super("Nested too deeply. The rest was not checked.", null, false, false);
    }
}
