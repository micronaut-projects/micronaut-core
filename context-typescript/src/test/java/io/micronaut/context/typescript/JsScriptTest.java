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
package io.micronaut.context.typescript;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.graalvm.polyglot.Source;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The JavaScript of the run time is kept as files among its resources: each is there, is JavaScript, says what it is,
 * and is named in a stack trace by where it is.
 */
class JsScriptTest {

    @Test
    void everyScriptIsAFileOfJavaScriptThatSaysWhatItIs() {
        Set<String> paths = new HashSet<>();
        try (Context context = Context.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()) {
            for (JsScript script : JsScript.values()) {
                String text = script.text();
                assertTrue(paths.add(script.path()), script.path());
                assertTrue(script.path().endsWith(".js"), script.path());
                assertTrue(text.startsWith("// "), () -> script.path() + " begins with a comment that says what it is");
                assertFalse(text.contains("\r"), script.path());
                if (script == JsScript.HELPERS_MODULE) {
                    context.parse(Source.newBuilder("js", text, script.path()).mimeType("application/javascript+module").buildLiteral());
                } else {
                    context.parse(script.source());
                    assertEquals("micronaut:runtime/" + script.path(), script.source().getName());
                }
            }
        }
    }

    @Test
    void aScriptIsReadOnceForEveryContext() {
        assertSame(JsScript.FETCH.source(), JsScript.FETCH.source());
        assertSame(JsScript.FETCH.text(), JsScript.FETCH.text());
    }

    @Test
    void anErrorThrownInAScriptNamesItsFile() {
        try (Context context = Context.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build()) {
            // the function of the file is called with nothing of what it takes, and fails where it first uses it
            PolyglotException failure = assertThrows(PolyglotException.class, () -> context.eval(JsScript.MAIN_CALL.source()).execute());
            boolean named = false;
            for (PolyglotException.StackFrame frame : failure.getPolyglotStackTrace()) {
                named |= frame.isGuestFrame() && frame.getSourceLocation() != null
                    && "micronaut:runtime/main/call.js".equals(frame.getSourceLocation().getSource().getName());
            }
            assertTrue(named, () -> "No frame of main/call.js in " + failure);
        }
    }
}
