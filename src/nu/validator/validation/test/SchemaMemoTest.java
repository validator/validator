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

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import org.xml.sax.InputSource;
import org.xml.sax.SAXParseException;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.DefaultHandler;

import nu.validator.gnu.xml.aelfred2.SAXDriver;
import nu.validator.vendor.thaiopensource.relaxng.exceptions.BadAttributeValueException;
import nu.validator.vendor.thaiopensource.util.PropertyMapBuilder;
import nu.validator.vendor.thaiopensource.validate.Schema;
import nu.validator.vendor.thaiopensource.validate.ValidateProperty;
import nu.validator.vendor.thaiopensource.validate.Validator;
import nu.validator.vendor.thaiopensource.validate.rng.CompactSchemaReader;

/**
 * Tests that what the schema library remembers about one name or value isn't
 * applied to another that the schema treats differently.
 */
public class SchemaMemoTest {

    private static int passed = 0;

    private static int failed = 0;

    // Returns, for each error, the explanations of the datatypes.
    private static List<String> getErrors(String schemaText, String document)
            throws Exception {
        List<String> errors = new ArrayList<>();
        DefaultHandler errorHandler = new DefaultHandler() {
            @Override
            public void error(SAXParseException e) {
                errors.add(e instanceof BadAttributeValueException
                        ? ((BadAttributeValueException) e).getExceptions().keySet().toString()
                        : "");
            }
        };
        PropertyMapBuilder properties = new PropertyMapBuilder();
        properties.put(ValidateProperty.ERROR_HANDLER, errorHandler);
        Schema schema = CompactSchemaReader.getInstance().createSchema(
                new InputSource(new StringReader(schemaText)),
                properties.toPropertyMap());
        Validator validator = schema.createValidator(
                properties.toPropertyMap());
        XMLReader reader = new SAXDriver();
        reader.setErrorHandler(errorHandler);
        reader.setContentHandler(validator.getContentHandler());
        reader.parse(new InputSource(new StringReader(document)));
        return errors;
    }

    // Each item is one element, checked in both orders.
    private static void expect(String name, String schema, String wrapper,
            String good, String bad) throws Exception {
        String start = "<" + wrapper + ">";
        String end = "</r>";
        for (String[] test : new String[][] { { good + good, "0" },
                { good + bad, "1" }, { bad + good, "1" } }) {
            int errors = getErrors(schema, start + test[0] + end).size();
            if (errors == Integer.parseInt(test[1])) {
                passed++;
                System.out.println("PASS: " + name + ": " + test[0]);
            } else {
                failed++;
                System.out.println("FAIL: " + name + ": " + test[0] + " gave "
                        + errors + " errors");
            }
        }
    }

    // Takes pairs of a value and a part of its explanation.
    private static void expectExplanations(String name, String type,
            String... pairs) throws Exception {
        String schema = "datatypes w = \"http://whattf.org/datatype-draft\"\n"
                + "element r { attribute b { w:integer \"bad\" }?, "
                + "element n { attribute a { " + type + " } }* }";
        StringBuilder document = new StringBuilder("<r>");
        for (int i = 0; i < pairs.length; i += 2) {
            document.append("<n a=\"" + pairs[i] + "\"/>");
        }
        List<String> errors = getErrors(schema, document + "</r>");
        boolean isExplained = errors.size() == pairs.length / 2;
        for (int i = 0; isExplained && i < errors.size(); i++) {
            isExplained = errors.get(i).contains(pairs[2 * i + 1]);
        }
        if (isExplained) {
            passed++;
            System.out.println("PASS: " + name);
        } else {
            failed++;
            System.out.println("FAIL: " + name + ": " + errors);
        }
    }

    public static void main(String[] args) throws Exception {
        String html = "datatypes w = \"http://whattf.org/datatype-draft\"\n";
        expect("valid and invalid values", html
                + "element r { element n { w:integer | w:integer \"0\" }* }",
                "r", "<n>1</n>", "<n>bad</n>");
        expect("positive and negative zero",
                "element r { element n { xsd:double \"0\" }* }", "r",
                "<n>-0</n>", "<n>5</n>");
        expect("excluded value",
                "element r { element n { xsd:integer - xsd:integer \"3\" }* }",
                "r", "<n>4</n>", "<n>3</n>");
        expect("excluded name", "element r { element * - blocked { empty }* }",
                "r", "<other/>", "<blocked/>");
        expect("names in and out of a namespace",
                "namespace a = \"u:a\"\nelement r { element a:* { empty }* }",
                "r xmlns:a=\"u:a\" xmlns:b=\"u:b\"", "<a:x/>", "<b:x/>");
        expect("excluded attribute name",
                "element r { element n { attribute * - blocked { text }* }* }",
                "r", "<n other=\"\"/>", "<n blocked=\"\"/>");
        expectExplanations("explanations of invalid integers",
                "w:integer | w:integer \"0\"", "bad", "saw \u201cb\u201d",
                "1x", "saw \u201cx\u201d", "bad", "saw \u201cb\u201d");
        expectExplanations("explanations of invalid dates",
                "w:date | w:date \"2000-01-01\"", "2000-13-01",
                "Month cannot be", "2000-01-99", "Day", "2000-13-01",
                "Month cannot be");

        System.out.println();
        System.out.println(
                "Results: " + passed + " passed, " + failed + " failed");
        System.exit(failed > 0 ? 1 : 0);
    }
}
