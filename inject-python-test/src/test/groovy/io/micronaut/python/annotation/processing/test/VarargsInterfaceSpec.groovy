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
package io.micronaut.python.annotation.processing.test

import io.micronaut.python.compiler.PyronautCompiler
import io.micronaut.python.processing.staticcompile.StaticCompilationMode

/**
 * A Java varargs method implemented by a Python method declaring {@code *args}: the trailing array the
 * Java caller passes arrives as the separate positional arguments {@code *args} collects, pooled or not,
 * compiled or not.
 */
class VarargsInterfaceSpec extends AbstractPythonTypeElementSpec {

    StaticCompilationMode mode = StaticCompilationMode.OFF

    @Override
    protected void configureCompiler(PyronautCompiler.Builder compilerBuilder) {
        compilerBuilder.staticCompilation(mode)
    }

    void "a Java varargs method implemented with *args receives each trailing value (pooled: #pooled, hinted: #hinted, static compilation: #staticMode)"() {
        given:
        mode = staticMode
        String signature = hinted ? 'self, prefix: str, *parts: str) -> str' : 'self, prefix, *parts)'
        def context = buildContext("""
from jakarta.inject import Singleton
from micronaut.context.python.scope import ContextPooled
from io.micronaut.python.annotation.processing.test import VarargsJoining

${pooled ? '@ContextPooled' : ''}
@Singleton
class Joiner(VarargsJoining):
    def join(${signature}:
        return prefix + ":" + str(len(parts)) + ":" + ",".join(parts)
""", true, ["micronaut.python.pool.size": 2])
        VarargsJoining joining = context.getBean(VarargsJoining)

        expect:
        joining.join("p", "a", "b") == "p:2:a,b"
        joining.join("p") == "p:0:"
        joining.join("p", "a") == "p:1:a"

        cleanup:
        context?.close()

        where:
        pooled | hinted | staticMode
        true   | false  | StaticCompilationMode.OFF
        true   | true   | StaticCompilationMode.OFF
        false  | false  | StaticCompilationMode.OFF
        false  | true   | StaticCompilationMode.OFF
        true   | true   | StaticCompilationMode.ALL
        false  | true   | StaticCompilationMode.ALL
    }
}
