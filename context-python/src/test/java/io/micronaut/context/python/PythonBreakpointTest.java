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
package io.micronaut.context.python;

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.PolyglotException;
import org.junit.jupiter.api.Test;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code breakpoint()} starts pdb, and continuing from it lets the code run on: an embedded context cannot
 * install the SIGINT handler that pdb installs by default when it continues.
 */
final class PythonBreakpointTest {

    // pdb reads "c" (continue) from stdin; its prompt goes to a buffer
    private static final String CONTINUE_FROM_BREAKPOINT = """
        import io, sys
        sys.stdin = io.StringIO("c\\n")
        sys.stdout = io.StringIO()
        def handle():
            value = 41
            breakpoint()
            return value + 1
        try:
            result = handle()
        finally:
            sys.stdout, sys.stdin = sys.__stdout__, sys.__stdin__
        result
        """;

    @Test
    void continuingFromBreakpointRunsTheRestOfTheCode() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals(42, context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT).asInt());
        }
    }

    @Test
    void theDefaultHookFailsToContinueInAnEmbeddedContext() {
        // the failure the runtime's hook avoids, so that this test notices when GraalPy no longer has it
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            PolyglotException failure = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT));

            assertTrue(failure.getMessage().contains("PermissionError"), failure.getMessage());
        }
    }

    @Test
    void anApplicationHookIsKept() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).build()) {
            context.eval(PYTHON, """
                import sys
                calls = []
                sys.breakpointhook = lambda *args, **kwargs: calls.append("own")
                """);
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals("own", context.eval(PYTHON, "breakpoint(); calls[0]").asString());
        }
    }
}
