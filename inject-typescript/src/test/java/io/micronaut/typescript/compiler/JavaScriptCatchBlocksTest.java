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
package io.micronaut.typescript.compiler;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Changes the catch blocks of emitted JavaScript, and nothing that only reads like one.
 */
class JavaScriptCatchBlocksTest {

    private static String convert(String source) {
        return JavaScriptCatchBlocks.convert(source, "caught");
    }

    @Test
    void whatABlockCaughtGoesThroughTheFunctionOnTheLineOfItsBrace() {
        assertEquals("""
            try {
                run();
            }
            catch (e) { e = caught(e);
                report(e);
            }
            """, convert("""
            try {
                run();
            }
            catch (e) {
                report(e);
            }
            """));
    }

    @Test
    void aPatternIsGivenWhatTheFunctionHandsBack() {
        assertEquals("try { run(); } catch (__micronautError) { let { message, cause = null } = caught(__micronautError); report(message); }",
            convert("try { run(); } catch ({ message, cause = null }) { report(message); }"));
    }

    @Test
    void aBlockWithoutABindingAndAMethodOfAPromiseAreLeftAlone() {
        String source = "try { run(); } catch { report(); }\npromise.catch((e) => { report(e); });\npromise?.catch(report);\n";
        assertEquals(source, convert(source));
    }

    @Test
    void whatOnlyReadsLikeABlockIsLeftAlone() {
        String source = """
            const text = "try {} catch (e) { }";
            const single = 'catch (e) { \\' }';
            // catch (e) {
            /* catch (e) { */
            const pattern = /catch \\(e\\) \\{[/"]/g;
            const ratio = total / count / 2;
            const template = `catch (e) { ${names.map((name) => `catch (${name}) {`).join(", ")} }`;
            """;
        assertEquals(source, convert(source));
    }

    @Test
    void aBlockInsideTheCodeOfATemplateIsChanged() {
        assertEquals("const text = `${(() => { try { return run(); } catch (e) { e = caught(e); return e.message; } })()} done`;",
            convert("const text = `${(() => { try { return run(); } catch (e) { return e.message; } })()} done`;"));
    }

    @Test
    void sourceThatCannotBeReadToItsEndIsRefused() {
        assertNull(convert("function broken() { try { run(); } catch (e) { report(e); }"));
        assertNull(convert("const text = 'never closed\n"));
    }
}
