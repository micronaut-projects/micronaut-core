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
package io.micronaut.python.processing.stub;

import io.micronaut.python.processing.staticcompile.Ir;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StubIrInspectorTest {

    @Test
    void detectsFixedSelfPropertyWithoutStringFalsePositives() {
        Ir.CompiledBody literalWithText = compiledBody(new Ir.Body(
            List.of(new Ir.Return(new Ir.Const("fixed=true", Ir.STRING))),
            List.of(1)
        ));
        assertFalse(StubIrInspector.hasFixedPropertyRead(literalWithText));

        Ir.CompiledBody nonFixedRead = compiledBody(new Ir.Body(
            List.of(new Ir.Return(new Ir.SelfProperty("count", Ir.LONG, false, false))),
            List.of(1)
        ));
        assertFalse(StubIrInspector.hasFixedPropertyRead(nonFixedRead));

        Ir.CompiledBody nestedFixedRead = compiledBody(new Ir.Body(
            List.of(new Ir.Try(
                new Ir.Body(List.of(new Ir.Return(new Ir.Binary("+", new Ir.Const(1L, Ir.LONG),
                    new Ir.SelfProperty("factor", Ir.LONG, false, true), Ir.LONG))), List.of(2)),
                List.of(),
                null
            )),
            List.of(1)
        ));
        assertTrue(StubIrInspector.hasFixedPropertyRead(nestedFixedRead));
    }

    private static Ir.CompiledBody compiledBody(Ir.Body body) {
        return new Ir.CompiledBody(
            "python.Sample",
            "compute",
            List.of(),
            List.of(),
            Ir.STRING,
            body,
            null,
            null,
            false,
            false,
            false,
            false,
            Ir.ExceptionCrossing.TRANSLATED,
            List.of(),
            false,
            null
        );
    }
}
