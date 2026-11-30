/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.typescript.tool;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JavaScript of a file of an npm package as the build reads it: what is a comment, and which calls of
 * {@code require} the file may never make.
 */
class JavaScriptCodeTest {

    @Test
    void aCommentIsBlankAndWhatLooksLikeOneInAStringATemplateOrARegularExpressionIsKept() {
        assertComments("a = 1; ", "// one", "\nb = \"// two\"; ", "/* three", "\n", " four */", " c = '/* five */' + 'it\\'s // six';\n");
        assertComments("d = `// seven ${ e ", "/* eight */", " + `/* ${f}` } // nine`; g = ", "// ten", "\n");
        assertComments("h = /[/\"]\\/\\/ eleven/.test(i) / 2 / j; k = 4 / 2; ", "// twelve", "\n");
        assertComments("l = (/\\/\\//).test(m); n = o++ / 2; ", "// thirteen \"", "\n", "/* fourteen */", " p = q[0] / 2; ", "/* fifteen");
        assertComments("function r() { return /'/; } ", "// sixteen", "\n({}) / 2; ", "// seventeen", "\r\ns = 1;");
    }

    @Test
    void whatDoesNotEndIsReadAsCode() {
        // a string that its line does not close, a slash that starts no regular expression, a template the file does
        // not close, and a brace that closes nothing
        assertComments("a = \"open\nb = 1; ", "// one", "\nc = d } / e; ", "// two", "\nf = `open ${ g ", "/* three */", " h");
    }

    @Test
    void aWordInAStringInTheTextOfATemplateOrInARegularExpressionIsQuoted() {
        String source = "one('two', \"three\", `four ${five + `six`} seven`, /eight/.test(nine), ten / eleven / twelve);";
        JavaScriptCode code = JavaScriptCode.read(source);
        for (String word : List.of("two", "three", "four", "six", "seven", "eight")) {
            assertTrue(code.isQuoted(source.indexOf(word)), word);
        }
        for (String word : List.of("one", "five", "test", "nine", "ten", "eleven", "twelve")) {
            assertFalse(code.isQuoted(source.indexOf(word)), word);
        }
    }

    @Test
    void aCallOfRequireInABlockOrAfterAConditionIsGuarded() {
        assertGuarded(false, "var a = require('a');");
        assertGuarded(false, "module.exports = { a: require('a') };");
        assertGuarded(false, "const { b } = c; const a = require('a');");
        assertGuarded(false, "exports.a = wrap({ b: 1 }, require('a'));");
        assertGuarded(false, "if (require('a').ready) { start(); }");
        assertGuarded(false, "var b = x ? 1 : 2; var a = require('a');");
        assertGuarded(false, "if (x) { y(); }\nvar a = require('a');");
        assertGuarded(false, "var b = () => { y(); };\nvar a = require('a');");
        assertGuarded(false, "var text = `${require('a').name}`;");
        assertGuarded(false, "var b = x?.y; var c = x.if(1); var a = require('a');");
        assertGuarded(false, "var a = x.require('a');");

        assertGuarded(true, "try { a = require('a'); } catch (e) {}");
        assertGuarded(true, "if (x) a = require('a');");
        assertGuarded(true, "if (x) { a = require('a'); }");
        assertGuarded(true, "if (x) y(); else a = require('a');");
        assertGuarded(true, "while (x) a = require('a');");
        assertGuarded(true, "var a = typeof window === 'undefined' ? require('a') : null;");
        assertGuarded(true, "var a = x ? { b: require('a') } : null;");
        assertGuarded(true, "var a = x && require('a');");
        assertGuarded(true, "var a = x || require('a');");
        assertGuarded(true, "var a = x ?? require('a');");
        assertGuarded(true, "exports.a = function () { return require('a'); };");
        assertGuarded(true, "exports.a = () => require('a');");
        assertGuarded(true, "exports.a = () => { return require('a'); };");
        assertGuarded(true, "module.exports = { get a() { return require('a'); } };");
        assertGuarded(true, "(function () { var a = require('a'); })();");
        assertGuarded(true, "var text = `${x ? require('a').name : ''}`;");
    }

    // The source is the parts one after the other, of which every second one is a comment
    private static void assertComments(String... parts) {
        StringBuilder source = new StringBuilder();
        StringBuilder expected = new StringBuilder();
        for (int i = 0; i < parts.length; i++) {
            source.append(parts[i]);
            expected.append(i % 2 == 0 ? parts[i] : " ".repeat(parts[i].length()));
        }
        assertEquals(expected.toString(), JavaScriptCode.read(source.toString()).text());
    }

    @Test
    void aLineThatEndsAStatementWithoutASemicolonEndsWhatMayNotRun() {
        assertGuarded(false, "if (x) y()\nvar a = require('a');");
        assertGuarded(false, "x && y()\nvar a = require('a');");
        assertGuarded(false, "if (x) y(); else z()\nvar a = require('a');");
        assertGuarded(true, "if (x)\n  require('a');");
        assertGuarded(true, "x &&\n  require('a');");
        assertGuarded(true, "if (x) y()\n  .then(() => require('a'));");
        assertGuarded(true, "var b = x\n  ? require('a') : null;");
    }

    private static void assertGuarded(boolean guarded, String source) {
        assertEquals(guarded, JavaScriptCode.read(source).isGuarded(source.indexOf("require(")), source);
    }
}
