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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The streams that are written to and that transform, and a stream that is read piped into them.
 */
class JsStreamsTest extends AbstractJsApiTest {

    private static final String EXPECTED = "streams.txt";

    private JsBean bean;

    @BeforeEach
    void module() {
        bean = bean("streams.js", "Streams");
    }

    @Test
    void aStreamTakesOneChunkAtATimeAndHoldsItsWriterBack() throws Exception {
        assertReturns(bean, EXPECTED, "writable");
        assertReturns(bean, EXPECTED, "sized");
        assertReturns(bean, EXPECTED, "strategies");
    }

    @Test
    void aStreamThatFailsOrIsAbortedRefusesWhatIsWritten() throws Exception {
        assertReturns(bean, EXPECTED, "failures");
    }

    @Test
    void aTransformGivesWhatItMakesOfWhatIsWritten() throws Exception {
        assertReturns(bean, EXPECTED, "transforms");
    }

    @Test
    void textIsEncodedAndDecodedAcrossChunks() throws Exception {
        assertReturns(bean, EXPECTED, "text");
    }

    @Test
    void aStreamIsPipedUntilEitherSideEndsOrFails() throws Exception {
        assertReturns(bean, EXPECTED, "pipes");
    }

    @Test
    void whatAPipeHasReadIsWrittenBeforeItEnds() throws Exception {
        assertReturns(bean, EXPECTED, "pipesInHand");
    }

    @Test
    void aPipeThatStillRunsHoldsNoChunkItHasPassedOn() throws Exception {
        for (boolean signalled : new boolean[] {false, true}) {
            assertEquals("waits", bean.callAsync("pipeMany", STRING, signalled).get(30, TimeUnit.SECONDS));
            assertNothingHeld();
            assertEquals("piped 150", bean.callAsync("finish", STRING).get(30, TimeUnit.SECONDS));
        }
    }

    @Test
    void aDestinationThatStaysOpenHoldsNoPipeThatHasEnded() throws Exception {
        assertEquals("waits", bean.callAsync("pipeInTurn", STRING).get(30, TimeUnit.SECONDS));
        assertNothingHeld();
        assertEquals("[object WritableStream]", bean.callAsync("finish", STRING).get(30, TimeUnit.SECONDS));
    }

    // Collects garbage and lets the loop turn until nothing holds what the pipe has let go of, or the rounds are over
    private void assertNothingHeld() throws Exception {
        String held = null;
        for (int round = 0; round < 50 && !"0".equals(held); round++) {
            System.gc();
            held = bean.callAsync("held", STRING).get(30, TimeUnit.SECONDS);
        }
        assertEquals("0", held);
    }
}
