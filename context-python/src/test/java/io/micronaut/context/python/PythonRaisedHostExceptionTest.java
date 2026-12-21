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
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PythonRaisedHostExceptionTest {

    @Test
    void javaCallersSeeApplicationSuppressionWithoutTruffleBookkeeping() {
        // https://github.com/micronaut-projects/micronaut-core/issues/13583
        try (Engine engine = GraalPyEngineFactory.buildPythonEngine();
             Context context = Context.newBuilder(PYTHON)
                 .allowAllAccess(true)
                 .engine(engine)
                 .exceptionHandler(GraalPyExceptionHandler.RETHROW_HOST_RUNTIME_EXCEPTION)
                 .build()) {
            Value action = context.eval(PYTHON, """
                from java.lang import IllegalArgumentException, UnsupportedOperationException

                def reject():
                    error = UnsupportedOperationException('cannot update')
                    error.addSuppressed(IllegalArgumentException('cleanup failed'))
                    raise error

                reject
                """);

            UnsupportedOperationException failure = assertThrows(UnsupportedOperationException.class, action::execute);
            Throwable[] suppressed = failure.getSuppressed();
            assertTrue(Arrays.stream(suppressed).anyMatch(entry -> "cleanup failed".equals(entry.getMessage())),
                () -> "Missing application-suppressed exception in " + Arrays.toString(suppressed));
            assertFalse(Arrays.stream(suppressed).anyMatch(PythonExceptions::isTruffleStackTrace),
                () -> "Java Throwable.getSuppressed() exposed Truffle LazyStackTrace: " + Arrays.toString(suppressed));
        }
    }
}
