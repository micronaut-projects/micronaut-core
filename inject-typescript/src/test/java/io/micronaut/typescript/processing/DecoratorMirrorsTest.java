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
package io.micronaut.typescript.processing;

import org.junit.jupiter.api.Test;

import java.math.BigInteger;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DecoratorMirrorsTest {

    @Test
    void aWholeNumberIsComparedWithoutLosingWhatADoubleHasNoRoomFor() {
        assertTrue(DecoratorMirrors.isWhole(Long.MAX_VALUE, Long.MIN_VALUE, Long.MAX_VALUE));
        assertTrue(DecoratorMirrors.isWhole(Long.MIN_VALUE, Long.MIN_VALUE, Long.MAX_VALUE));
        assertFalse(DecoratorMirrors.isWhole(Long.MAX_VALUE, Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertFalse(DecoratorMirrors.isWhole(BigInteger.valueOf(Long.MAX_VALUE).add(BigInteger.ONE), Long.MIN_VALUE, Long.MAX_VALUE));
        // 2^63 as a double is one more than the largest long
        assertFalse(DecoratorMirrors.isWhole(Math.pow(2, 63), Long.MIN_VALUE, Long.MAX_VALUE));
        assertTrue(DecoratorMirrors.isWhole(-Math.pow(2, 63), Long.MIN_VALUE, Long.MAX_VALUE));
        assertTrue(DecoratorMirrors.isWhole(2147483647.0, Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertFalse(DecoratorMirrors.isWhole(2147483648.0, Integer.MIN_VALUE, Integer.MAX_VALUE));
        assertFalse(DecoratorMirrors.isWhole(1.5, Integer.MIN_VALUE, Integer.MAX_VALUE));
    }
}
