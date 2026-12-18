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

import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The timers of an event loop read their arguments as Node.js does.
 */
class JsTimersTest extends AbstractJsApiTest {

    @Test
    void aDelayIsReadAsNodeJsReadsIt() throws Exception {
        JsEventLoop loop = group.first();
        assertEquals("100 100 100 1 1 1 1 1 2147483647", loop.submit(() -> {
            StringBuilder delays = new StringBuilder();
            for (String delay : new String[] {"100", "'100'", "' 100 '", "'soon'", "0", "-5", "undefined", "2147483648", "2147483647"}) {
                if (!delays.isEmpty()) {
                    delays.append(' ');
                }
                delays.append(JsTimers.delay(loop.context().eval("js", delay)));
            }
            return delays.toString();
        }).get(10, TimeUnit.SECONDS));
    }

    // a timer is numbered from one, and what is no function is refused, as Node.js refuses it
    @Test
    void aTimerIsNumberedAndWantsAFunction() throws Exception {
        JsEventLoop loop = group.first();
        assertEquals("number true refused refused", loop.submit(() -> loop.context().eval("js", """
            (() => {
                const id = setTimeout(() => {}, "10");
                clearTimeout(id);
                const refused = (call) => {
                    try {
                        call();
                        return "nothing thrown";
                    } catch (e) {
                        return String(e).includes('"callback" argument') ? "refused" : String(e);
                    }
                };
                return [typeof id, id > 0, refused(() => setTimeout()), refused(() => setImmediate("not a function"))].join(" ");
            })()
            """).asString()).get(10, TimeUnit.SECONDS));
    }
}
