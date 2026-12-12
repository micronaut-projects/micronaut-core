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

import io.micronaut.typescript.compiler.SourceWraps.Wrap;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Puts what the build writes around places of a source in the order that keeps each inside the next.
 */
class SourceWrapsTest {

    @Test
    void aSourceWithNothingAroundItIsLeftAsItIs() {
        assertEquals("await x", SourceWraps.apply("await x", List.of()));
    }

    @Test
    void whatStartsTogetherOpensOutermostFirstAndWhatEndsTogetherClosesInnermostFirst() {
        // await x: around the whole, and two around the operand, of which the lower rank is the outer
        String text = "await x";
        List<Wrap> wraps = List.of(
            new Wrap(6, 7, "single(", ")", 2),
            new Wrap(0, 7, "value(", ",resume)", 3),
            new Wrap(6, 7, "value(", ",letGo)", 1));
        assertEquals("value(await value(single(x),letGo),resume)", SourceWraps.apply(text, wraps));
    }

    @Test
    void anAwaitThatIsTheOperandOfAnotherIsInsideWhatIsAroundThatOperand() {
        // await await x: the inner await is the operand of the outer, text for text
        String text = "await await x";
        List<Wrap> wraps = List.of(
            new Wrap(0, 13, "V(", ",R)", 3),
            new Wrap(6, 13, "V(", ",L)", 1),
            new Wrap(6, 13, "V(", ",R)", 3),
            new Wrap(12, 13, "V(", ",L)", 1));
        assertEquals("V(await V(V(await V(x,L),R),L),R)", SourceWraps.apply(text, wraps));
    }

    @Test
    void whatHoldsNoTextIsPutBetweenWhatEndsAndWhatStartsAtItsPlace() {
        // {a}{b}: something at the start of the second block, which begins where nothing of the first is left open
        String text = "{a}catch{b}";
        List<Wrap> wraps = List.of(
            new Wrap(1, 2, "<", ">", 0),
            new Wrap(9, 9, "back;", "", 0),
            new Wrap(9, 10, "V(", ")", 3));
        assertEquals("{<a>}catch{back;V(b)}", SourceWraps.apply(text, wraps));
    }

    @Test
    void theBodyOfAFunctionIsOutsideAStatementThatIsAllOfIt() {
        String text = "{for(;;){}}";
        List<Wrap> wraps = List.of(
            new Wrap(1, 10, "{", "back}", 0),
            new Wrap(1, 10, "declare;try{", "}finally{}", -1));
        assertEquals("{declare;try{{for(;;){}back}}finally{}}", SourceWraps.apply(text, wraps));
    }
}
