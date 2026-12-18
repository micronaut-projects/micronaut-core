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
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code breakpoint()} starts pdb, and continuing from it lets the code run on: an embedded context cannot
 * install the SIGINT handler that pdb installs by default when it continues, so the runtime makes pdb not install
 * it. {@code breakpoint()} and {@code PYTHONBREAKPOINT} are otherwise Python's own.
 */
final class PythonBreakpointTest {

    // pdb reads its commands from stdin; what it prints goes to a buffer. The result is the return value of
    // handle() and what pdb printed
    private static final String BREAK_IN_HANDLE = """
        import io, sys
        sys.stdin = io.StringIO(COMMANDS)
        sys.stdout = io.StringIO()
        def handle():
            value = 41
            BREAKPOINT
            return value + 1
        try:
            result = handle()
            printed = sys.stdout.getvalue()
        finally:
            sys.stdout, sys.stdin = sys.__stdout__, sys.__stdin__
        (result, printed)
        """;

    // "p value" prints a local of the frame that called breakpoint(), then "c" continues
    private static final String CONTINUE_FROM_BREAKPOINT = breakInHandle("breakpoint()");

    private static String breakInHandle(String breakpoint) {
        return BREAK_IN_HANDLE.replace("COMMANDS", "\"p value\\nc\\n\"").replace("BREAKPOINT", breakpoint);
    }

    /**
     * A context whose {@code breakpoint()} goes to pdb whatever the environment of the developer running the test:
     * an empty {@code PYTHONBREAKPOINT} is the default hook.
     */
    private static Context defaultPdbContext() {
        return Context.newBuilder(PYTHON).allowAllAccess(true).environment("PYTHONBREAKPOINT", "").build();
    }

    @Test
    void continuingFromBreakpointRunsTheRestOfTheCode() {
        try (Context context = defaultPdbContext()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            Value outcome = context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT);

            assertEquals(42, outcome.getArrayElement(0).asInt());
            // pdb stopped in handle(): a hook that did nothing would return 42 too
            assertTrue(outcome.getArrayElement(1).asString().contains("41"), outcome.getArrayElement(1).asString());
        }
    }

    @Test
    void theHeaderOfBreakpointIsPrinted() {
        try (Context context = defaultPdbContext()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            Value outcome = context.eval(PYTHON, breakInHandle("breakpoint(header=\"before dispatch\")"));

            assertEquals(42, outcome.getArrayElement(0).asInt());
            String printed = outcome.getArrayElement(1).asString();
            assertTrue(printed.contains("before dispatch"), printed);
            assertTrue(printed.contains("41"), printed);
        }
    }

    @Test
    void anArgumentPdbDoesNotTakeIsATypeError() {
        try (Context context = defaultPdbContext()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            PolyglotException failure = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, breakInHandle("breakpoint(\"before dispatch\")")));

            assertTrue(failure.getMessage().contains("TypeError"), failure.getMessage());
        }
    }

    @Test
    void aHookNamedByPythonBreakpointIsCalledFromTheApplicationFrame() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true)
            .environment("PYTHONBREAKPOINT", "breakpoint_recorder.hook")
            .build()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals("handle", context.eval(PYTHON, """
                import sys, types
                callers = []
                recorder = types.ModuleType("breakpoint_recorder")
                recorder.hook = lambda *args, **kwargs: callers.append(sys._getframe(1).f_code.co_name)
                sys.modules["breakpoint_recorder"] = recorder
                def handle():
                    breakpoint()
                handle()
                callers[0]
                """).asString());
        }
    }

    @Test
    void aHookNamedByPythonBreakpointAfterTheRuntimeLoadsIsCalledFromTheApplicationFrame() {
        try (Context context = defaultPdbContext()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals("handle", context.eval(PYTHON, """
                import os, sys, types
                callers = []
                recorder = types.ModuleType("breakpoint_recorder")
                recorder.hook = lambda *args, **kwargs: callers.append(sys._getframe(1).f_code.co_name)
                sys.modules["breakpoint_recorder"] = recorder
                os.environ["PYTHONBREAKPOINT"] = "breakpoint_recorder.hook"
                def handle():
                    breakpoint()
                handle()
                callers[0]
                """).asString());
        }
    }

    @Test
    void continuingWorksOnceADisabledBreakpointIsEnabledAgain() {
        try (Context context = Context.newBuilder(PYTHON).allowAllAccess(true).environment("PYTHONBREAKPOINT", "0").build()) {
            PythonContextRuntime.helper(context, "__micronaut_import_module");
            // turned off, breakpoint() does nothing: pdb neither reads its commands nor prints
            Value disabled = context.eval(PYTHON, breakInHandle("breakpoint()"));
            assertEquals(42, disabled.getArrayElement(0).asInt());
            assertEquals("", disabled.getArrayElement(1).asString());
            context.eval(PYTHON, "import os; os.environ['PYTHONBREAKPOINT'] = ''");

            Value outcome = context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT);

            assertEquals(42, outcome.getArrayElement(0).asInt());
            assertTrue(outcome.getArrayElement(1).asString().contains("41"), outcome.getArrayElement(1).asString());
        }
    }

    @Test
    void theRuntimeLoadsWhenTheApplicationDisablesPdb() {
        try (Context context = defaultPdbContext()) {
            // Python's way to turn an import off
            context.eval(PYTHON, "import sys; sys.modules['pdb'] = None");

            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals("ModuleNotFoundError", context.eval(PYTHON, """
                try:
                    import pdb
                except ImportError as e:
                    outcome = type(e).__name__
                outcome
                """).asString());
        }
    }

    @Test
    void continuingWorksWhenPdbWasImportedBeforeTheRuntime() {
        try (Context context = defaultPdbContext()) {
            context.eval(PYTHON, "import pdb");
            PythonContextRuntime.helper(context, "__micronaut_import_module");

            assertEquals(42, context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT).getArrayElement(0).asInt());
        }
    }

    @Test
    void theDefaultHookFailsToContinueInAnEmbeddedContext() {
        // the failure the runtime avoids, so that this test notices when GraalPy no longer has it
        try (Context context = defaultPdbContext()) {
            PolyglotException failure = assertThrows(PolyglotException.class,
                () -> context.eval(PYTHON, CONTINUE_FROM_BREAKPOINT));

            assertTrue(failure.getMessage().contains("PermissionError"), failure.getMessage());
        }
    }

    @Test
    void anApplicationHookIsKept() {
        try (Context context = defaultPdbContext()) {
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
