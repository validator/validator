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

package nu.validator.validation.test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.lang.ref.Reference;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Random;

import org.w3c.css.parser.CssFouffa;
import org.w3c.css.parser.Errors;
import org.w3c.css.parser.analyzer.NestingException;
import org.w3c.css.util.ApplContext;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;

import nu.validator.io.RequestLimit;
import nu.validator.io.RequestLimitException;
import nu.validator.messages.GnuMessageEmitter;
import nu.validator.messages.MessageEmitterAdapter;
import nu.validator.servlet.imagereview.ImageCollector;
import nu.validator.validation.SimpleDocumentValidator;
import nu.validator.vendor.relaxng.datatype.Datatype;
import nu.validator.vendor.relaxng.datatype.DatatypeBuilder;
import nu.validator.vendor.thaiopensource.datatype.xsd.DatatypeLibraryFactoryImpl;
import nu.validator.xml.SystemErrErrorHandler;

/**
 * Tests that small hostile documents don't use much time or memory.
 */
public class ResourceLimitsTest {

    private static final int MAX_MILLIS = 10000;

    private static final int MAX_MEGABYTES = 50;

    private static final ThreadMXBean THREADS = ManagementFactory.getThreadMXBean();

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

    private static String check(String document, boolean xml)
            throws Exception {
        return check(new SimpleDocumentValidator(false, false), document, xml);
    }

    private static String check(SimpleDocumentValidator validator,
            String document, boolean xml) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MessageEmitterAdapter errorHandler = new MessageEmitterAdapter(null,
                validator.getSourceCode(), false,
                new ImageCollector(validator.getSourceCode()), 0, true,
                new GnuMessageEmitter(out, false));
        errorHandler.setHtml(!xml);
        errorHandler.start(null);
        validator.setUpMainSchema("http://s.validator.nu/html5-all.rnc",
                new SystemErrErrorHandler());
        validator.setUpValidatorAndParsers(errorHandler, false, false);
        InputSource source = new InputSource(new ByteArrayInputStream(
                document.getBytes(StandardCharsets.UTF_8)));
        try {
            if (xml) {
                validator.checkXmlInputSource(source);
            } else {
                validator.checkHtmlInputSource(source);
            }
        } catch (SAXException e) {
            // A fatal error, which is in the output too
        }
        errorHandler.end("", "", "");
        return out.toString("UTF-8");
    }

    private static void expectFast(String name, String document, boolean xml,
            String expected) throws Exception {
        // CPU time, so that a busy machine doesn't fail the test
        long start = THREADS.getCurrentThreadCpuTime();
        String output = check(document, xml);
        long millis = (THREADS.getCurrentThreadCpuTime() - start) / 1000000;
        expect(name + ", " + millis + " ms",
                millis < MAX_MILLIS && output.contains(expected),
                output.substring(0, Math.min(500, output.length())));
    }

    private static String math(String content) {
        return "<p><math>" + content + "</math></p>";
    }

    private static boolean isPatternStopped() throws Exception {
        DatatypeBuilder builder = new DatatypeLibraryFactoryImpl().createDatatypeLibrary(
                "http://www.w3.org/2001/XMLSchema-datatypes").createDatatypeBuilder(
                        "string");
        builder.addParameter("pattern", "a*a*a*a*b", null);
        Datatype datatype = builder.createDatatype();
        RequestLimit.start(100);
        try {
            datatype.isValid("a".repeat(3000), null);
            return false;
        } catch (RequestLimitException e) {
            return true;
        } finally {
            RequestLimit.clear();
        }
    }

    private static void expectNestingLimit(String start, String middle,
            String end, boolean xml, String before, String after,
            String error) throws Exception {
        for (int depth : new int[] { 400, 30000 }) {
            String output = check(before + start.repeat(depth) + middle
                    + end.repeat(depth) + after, xml);
            boolean isReported = output.contains(error);
            expect(start.trim() + " nested " + depth + " levels deep",
                    isReported == (depth > 500)
                            && !output.contains("StackOverflow"),
                    output.substring(0, Math.min(500, output.length())));
        }
    }

    private static boolean isParserReusable() throws Exception {
        ApplContext ac = new ApplContext("en");
        ac.setCssVersionAndProfile("css3svg");
        URL url = new URL("file://localhost/a");
        CssFouffa parser = new CssFouffa(ac, brackets(), url);
        try {
            for (int i = 0; i < 6; i++) {
                for (int j = 0; j < 100; j++) {
                    parser.getNextToken();
                }
                parser.ReInit(ac, brackets(), url);
            }
        } catch (NestingException e) {
            return false;
        }
        return true;
    }

    private static ByteArrayInputStream brackets() {
        return new ByteArrayInputStream(
                "[".repeat(100).getBytes(StandardCharsets.UTF_8));
    }

    private static void expectNestedCssStopped() throws Exception {
        String document = html("<style>" + "@media print{".repeat(450)
                + "a{color:x;}".repeat(9000) + "</style>", "<p>x</p>");
        RequestLimit.start(200);
        long start = THREADS.getCurrentThreadCpuTime();
        boolean isStopped = false;
        try {
            check(document, false);
        } catch (RequestLimitException e) {
            isStopped = true;
        } finally {
            RequestLimit.clear();
        }
        long millis = (THREADS.getCurrentThreadCpuTime() - start) / 1000000;
        expect("time limit in nested CSS, " + millis + " ms",
                isStopped && millis < MAX_MILLIS, "");
    }

    private static String attributeSets() {
        String[] attributes = { "accesskey=a", "autofocus", "dir=ltr", "hidden",
                "inert", "lang=en", "nonce=a", "slot=a", "tabindex=0",
                "title=a", "contenteditable", "draggable=true",
                "enterkeyhint=go", "inputmode=url", "popover", "onclick=a",
                "onblur=a", "oncopy=a", "oncut=a", "onplay=a", "onload=a",
                "onkeyup=a", "onfocus=a", "onended=a", "onclose=a" };
        Random random = new Random(1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 150; i++) {
            sb.append("<input");
            for (String attribute : attributes) {
                if (random.nextBoolean()) {
                    sb.append(' ').append(attribute);
                }
            }
            sb.append('>');
        }
        return sb.toString();
    }

    // Both items at each level refer to both items at the next.
    private static String itemGraph(int levels) {
        StringBuilder sb = new StringBuilder(
                "<div itemscope itemref=\"a0 b0\"></div>");
        for (int i = 0; i < levels; i++) {
            for (String name : new String[] { "a", "b" }) {
                sb.append("<div itemprop=\"p\" itemscope id=\"" + name + i
                        + "\"" + (i + 1 < levels ? " itemref=\"a" + (i + 1)
                                + " b" + (i + 1) + "\"" : "")
                        + "></div>");
            }
        }
        // An item that has two references to the same element
        return sb + "<div itemscope itemref=\"c c\"></div>"
                + "<p id=\"c\" itemprop=\"p\">x</p>";
    }

    private static long usedMegabytes() {
        System.gc();
        return ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()
                >> 20;
    }

    private static void expectSmall(String name, String document, boolean xml,
            String expected) throws Exception {
        long before = usedMegabytes();
        SimpleDocumentValidator validator = new SimpleDocumentValidator(false,
                false);
        String output = check(validator, document, xml);
        long used = usedMegabytes() - before;
        Reference.reachabilityFence(validator);
        expect(name + ", " + used + " MB",
                used < MAX_MEGABYTES && output.contains(expected),
                output.substring(Math.max(0, output.length() - 500)));
    }

    private static String html(String head, String body) {
        return "<!DOCTYPE html><html lang=\"en\"><head><title>t</title>" + head
                + "</head><body>" + body + "</body></html>";
    }

    private static String xhtml(String dtd, String body) {
        return "<!DOCTYPE html [" + dtd
                + "]><html xmlns=\"http://www.w3.org/1999/xhtml\" lang=\"en\">"
                + "<head><title>t</title></head><body>" + body
                + "</body></html>";
    }

    private static String nestedEntities(int depth) {
        StringBuilder sb = new StringBuilder("<!ENTITY a0 \"aaaaaaaaaa\">");
        for (int i = 1; i <= depth; i++) {
            sb.append("<!ENTITY a" + i + " \"" + ("&a" + (i - 1) + ";").repeat(10)
                    + "\">");
        }
        return sb.toString();
    }

    public static void main(String[] args) throws Exception {
        THREADS.setThreadCpuTimeEnabled(true);
        String limit = "Entities expand to too much text.";
        expectFast("nested entities in an attribute",
                xhtml(nestedEntities(10), "<p title=\"&a10;\">x</p>"), true,
                limit);
        expectFast("nested entities in text",
                xhtml(nestedEntities(10), "<p>&a10;</p>"), true, limit);
        expectFast("one long entity",
                xhtml("<!ENTITY a \"" + "a".repeat(100000) + "\">",
                        "<p>" + "&a;".repeat(100000) + "</p>"),
                true, limit);
        expectFast("one long default attribute value",
                xhtml("<!ATTLIST br title CDATA \"" + "a".repeat(100000)
                        + "\">", "<p>" + "<br/>".repeat(100000) + "</p>"),
                true, limit);
        StringBuilder defaults = new StringBuilder("<!ATTLIST i ");
        for (int i = 0; i < 1000; i++) {
            defaults.append("data-a" + i + " CDATA \"\" ");
        }
        expectFast("many empty default attribute values",
                xhtml(defaults + ">", "<p>" + "<i/>".repeat(10000) + "</p>"),
                true, limit);
        StringBuilder implied = new StringBuilder("<!ATTLIST i ");
        for (int i = 0; i < 20000; i++) {
            implied.append("data-a" + i + " CDATA #IMPLIED ");
        }
        expectFast("many attributes without default values",
                xhtml(implied + ">", "<p>" + "<i/>".repeat(50000) + "</p>"),
                true, "");
        expectFast("entity with many elements",
                xhtml("<!ENTITY e \"" + "<i/>".repeat(40000) + "\">",
                        "<p>" + "&e;".repeat(10) + "</p>"),
                true, "");
        String overridden = check(xhtml("<!ATTLIST i title CDATA \""
                + "a".repeat(10000) + "\">", "<p>"
                        + "<i title=\"\"/>".repeat(300) + "</p>"), true);
        expect("default attribute values that aren't used",
                !overridden.contains(limit), overridden);
        String few = check(xhtml(nestedEntities(3), "<p>&a3;</p>").replace(
                " lang=", " xml:lang="), true);
        expect("few entities", few.isEmpty(), few);

        String spaces = " ".repeat(500000);
        expectFast("spaces around a duration", html("", "<p><time datetime=\""
                + spaces + "1" + spaces + "!\">x</time></p>"), false,
                "datetime");
        expectFast("spaces in durations",
                html("", "<p><time datetime=\"" + "1h   ".repeat(20000)
                        + spaces + "!\">x</time></p>"),
                false, "datetime");
        expectFast("message quoting a long attribute value",
                html("", "<p dir=\"" + spaces + "\">x</p>"), false, "dir");
        for (String value : new String[] { " 1h 30m ", "1.5s", "  2w 3d\n",
                "2026-12-30", "PT4H18M3S", " 12:30 " }) {
            String output = check(html("", "<p><time datetime=\"" + value
                    + "\">x</time></p>"), false);
            expect("datetime \"" + value.trim() + "\"", output.isEmpty(),
                    output);
        }

        String style = "<style>%s</style>";
        expectFast("one long declaration", html(String.format(style,
                "a{x:" + " 1".repeat(200000) + ";}"), ""), false, "CSS");
        expectFast("declarations with unmatched closing parentheses",
                html(String.format(style,
                        "a{" + "x:);".repeat(20000) + "}"), ""),
                false, "CSS");
        expectFast("declarations with unmatched opening parentheses",
                html(String.format(style,
                        "a{" + "x:f(;".repeat(20000) + "}"), ""),
                false, "CSS");
        expectFast("declarations in nested parentheses",
                html(String.format(style, "a{" + "x:f(;".repeat(20000)
                        + ")".repeat(20000) + "}"), ""),
                false, "CSS");
        expectFast("at-rules with unmatched opening parentheses",
                html(String.format(style,
                        "a{" + "@x f(;".repeat(20000) + "}"), ""),
                false, "CSS");
        expectFast("declarations without semicolons",
                html(String.format(style, "a{" + "b:c ".repeat(50000) + "}"),
                        ""),
                false, "CSS");
        expectFast("nested selector lists",
                html(String.format(style, ".a,.b{".repeat(200) + "color:red"
                        + "}".repeat(200)), ""),
                false, "");
        expectFast("lexical errors in declarations",
                html(String.format(style, "a{" + "b:c \\\n".repeat(20000) + "}"),
                        ""),
                false, "CSS");
        expectFast("deeply nested rules",
                html(String.format(style, "a{".repeat(1000) + "color:red"
                        + "}".repeat(1000)), ""),
                false, "");
        expectFast("nested scopes",
                html(String.format(style, "@scope(:scope,:scope){".repeat(40)
                        + "a{color:red}" + "}".repeat(40)), ""),
                false, "");
        expectFast("one long selector",
                html(String.format(style, "a ".repeat(50000) + "{color:red}"),
                        ""),
                false, "");
        StringBuilder list = new StringBuilder("a");
        for (int i = 0; i < 5000; i++) {
            list.append(",.c" + i);
        }
        expectFast("many media rules nested in a long selector list",
                html(String.format(style, list + "{"
                        + "@media screen{color:red}".repeat(2000) + "}"), ""),
                false, "");
        expectFast("many declarations nested in a long selector list",
                html(String.format(style, list + "{"
                        + "color:red;&:hover{color:red}".repeat(2000) + "}"),
                        ""),
                false, "");
        for (String css : new String[] { "text-combine-upright:digits 2",
                "text-combine-upright:all",
                // The hash code of "prg5erve" is the same as that of "preserve".
                "voice-family:prg5erve,male" }) {
            String output = check(html(String.format(style, "a{" + css + "}"),
                    ""), false);
            expect(css, output.isEmpty(), output);
        }
        // These have the same hash codes as "center" and "text".
        for (String css : new String[] { "text-align:cep6er",
                "font-variant-emoji:tez6" }) {
            String output = check(html(String.format(style, "a{" + css + "}"),
                    ""), false);
            expect(css, output.contains("value"), output);
        }
        String nested = check(html(String.format(style,
                "a{color:red; &:hover{color:blue} b:not(i){color:red}}"), ""),
                false);
        expect("nested style rules", nested.isEmpty(), nested);

        String stored = check(html(String.format(style, "}".repeat(10050)), ""),
                false);
        expect("more CSS errors than are stored",
                stored.split("Parse Error").length - 1 == Errors.MAX_ERRORS
                        && stored.contains("Too many errors."),
                stored.substring(Math.max(0, stored.length() - 500)));
        StringBuilder srcset = new StringBuilder();
        for (int i = 1; i <= 150000; i++) {
            srcset.append("a " + i + "w,");
        }
        expectFast("srcset with many widths",
                html("", "<p><img alt=\"\" src=\"a\" sizes=\"1px\" srcset=\""
                        + srcset + "b 1w\"></p>"),
                false, "Width for image");
        expectFast("items that many paths lead to", html("", itemGraph(40)),
                false, "redundant references");
        RequestLimit.start(MAX_MILLIS);
        try {
            expectFast("long Content-Security-Policy",
                    html("<meta http-equiv=\"Content-Security-Policy\" content=\""
                            + "script-src 'self'" + " a.example".repeat(100000)
                            + "\">", ""),
                    false, "longer than");
        } finally {
            RequestLimit.clear();
        }
        expectFast("many rules in a style element in body",
                html("", "<style>" + "a{}\n".repeat(100000) + "</style>"),
                false, ":100000.");
        expectFast("nested group rules in a style element in body",
                html("", "<style>" + "@media all{".repeat(50000)
                        + "a{}</style>"),
                false, "Nested too deeply");
        String many = " ".repeat(50000);
        expectFast("spaces in a MathML length",
                html("", math("<mspace width=\"" + many + "!\"/>")), false,
                "width");
        expectFast("spaces in an mpadded length",
                html("", math("<mpadded width=\"" + many
                        + "!\"><mi>a</mi></mpadded>")),
                false, "width");
        expectFast("number with many digits",
                html("", math("<mstack><msrow position=\""
                        + "7".repeat(1000000)
                        + "\"><mn>1</mn></msrow></mstack>")),
                false, "position");
        expect("time limit in a schema pattern", isPatternStopped(), "");
        expectNestedCssStopped();

        String marks = "x" + "\u0301\u0323".repeat(200000);
        String form = "Normalization Form C";
        expectFast("combining characters in text",
                html("", "<p>" + marks + "</p>"), false, form);
        expectFast("combining characters in an attribute",
                html("", "<p title=\"" + marks + "\">x</p>"), false, form);
        expectFast("combining characters in a processing instruction",
                xhtml("", "<p>x<?a " + marks + "?></p>"), true, form);
        expectFast("number with many digits in JSON",
                "<!DOCTYPE html><html lang=en><title>x</title>"
                        + "<script type=importmap>{\"a\":" + "9".repeat(1500000)
                        + "}</script>",
                false, "a number of more than 1000 characters");
        StringBuilder attributeList = new StringBuilder("<!ENTITY e \"<p");
        for (int i = 0; i < 100000; i++) {
            attributeList.append(" a").append(i).append("=''");
        }
        expectFast("element with many attributes in an entity",
                xhtml(attributeList + "/>\">", "&e;"), true, "a99999");
        StringBuilder chain = new StringBuilder(
                "<div itemscope itemref=a0></div>");
        for (int i = 0; i < 35000; i++) {
            chain.append("<div itemprop=p itemscope id=a" + i + " itemref=a"
                    + (i + 1) + "></div>");
        }
        expectFast("long chain of microdata items", html("", chain.toString()),
                false, "a35000");

        for (String rule : new String[] { ".a\\( {color:red}",
                "a{color:red;width:calc(1px + (2px))}" }) {
            String output = check("<!DOCTYPE html><html lang=en><title>x</title>"
                    + "<style>" + rule.repeat(1000) + "</style><p>x</p>", false);
            expect("not nested: " + rule, output.isEmpty(),
                    output.substring(0, Math.min(500, output.length())));
        }
        for (String rule : new String[] { "a:not(.b {color:red}",
                "a{width:calc(1px;}" }) {
            String output = check("<!DOCTYPE html><html lang=en><title>x</title>"
                    + "<style>" + rule.repeat(1000) + "</style><p>x</p>", false);
            expect("not nested, with errors: " + rule,
                    output.contains("Parse Error")
                            && !output.contains("Nested too"),
                    output.substring(0, Math.min(500, output.length())));
        }

        String css = "Nested too deeply";
        String recovery = check(html(String.format(style, "@media screen x"
                + "[".repeat(501) + ";"), ""), false);
        expect("nesting after an error in a media query",
                recovery.contains(css), recovery);
        expect("reused CSS parser", isParserReusable(), "");
        String head = "<!DOCTYPE html><html lang=en><title>x</title><style>";
        for (String rule : new String[] { "@media print{",
                "@supports (color:red){", "@layer a{", "@scope (a){", "a{" }) {
            expectNestingLimit(rule, "", "}", false, head, "</style>", css);
        }
        expectNestingLimit(":not(", "a", ")", false, head, "{}</style>", css);
        expectNestingLimit("(", "width>1px", ")", false, head + "@media ",
                "{}</style>", css);
        expectNestingLimit("calc(", "1px", ")", false, head + "a{width:",
                "}</style>", css);
        String json = "nested more than 500 levels deep";
        for (String type : new String[] { "importmap", "speculationrules" }) {
            expectNestingLimit("{\"a\":", "1", "}", false,
                    head + "</style><script type=" + type + ">", "</script>",
                    json);
        }
        String xml = "levels deep";
        expectNestingLimit("<b>", "x", "</b>", true,
                xhtml("", "<p>@</p>").split("@")[0],
                xhtml("", "<p>@</p>").split("@")[1], xml);
        expectNestingLimit("(", "b", ")", true, "<!DOCTYPE html [<!ELEMENT a ",
                ">]>" + xhtml("", "<p>x</p>").replaceFirst("(?s)^.*?(?=<html)",
                        ""),
                xml);
        expectFast("long host", html("", "<p><a href=\"http://"
                + "\u00e9.".repeat(300000) + "\">x</a></p>"), false,
                "too long");
        expectFast("long xml:id value", xhtml("", "<p xml:id=\"a"
                + "b".repeat(50000) + "\">x</p>"), true,
                "not allowed on XHTML element");
        StringBuilder names = new StringBuilder();
        StringBuilder namespaces = new StringBuilder();
        StringBuilder values = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            names.append("<p a" + i + "=\"\"/><b" + i + "/>");
            namespaces.append("<p xmlns:a=\"u:" + i + "\" a:b=\"\"/>");
        }
        for (int i = 0; i < 25000; i++) {
            values.append("<input type=\"t" + i + "\"/>");
        }
        expectSmall("many sets of attributes", html("", attributeSets()
                + "<input type=last>"), false, "last");
        expectSmall("many unknown names", xhtml("", names.toString()), true,
                "a4999");
        expectSmall("many namespaces", xhtml("", namespaces.toString()), true,
                "u:4999");
        expectSmall("many unknown values", xhtml("", values.toString()), true,
                "t24999");

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }
}
