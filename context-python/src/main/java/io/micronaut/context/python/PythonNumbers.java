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

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;

/**
 * Python's equality of the boxed numbers a compiled body holds, for {@link PythonStatic}: an {@code int},
 * a {@code float} and a {@code bool} of the same value are equal and hash alike in Python, where Java's
 * {@code equals} tells {@code 1L} from {@code 1}, {@code 1.0} and {@code true}.
 *
 * @since 5.3.1
 */
@Internal
final class PythonNumbers {

    // 2^63, the first double above every long
    private static final double TWO_POW_63 = 0x1p63;

    private PythonNumbers() {
    }

    static boolean isNaN(@Nullable Object value) {
        return value instanceof Double d && d.isNaN() || value instanceof Float f && f.isNaN();
    }

    /**
     * @param value A value
     * @return Whether the value is one of the boxed numbers a Python {@code int}, {@code float} or
     * {@code bool} becomes; other {@link Number} implementations compare with {@code equals}, as GraalPy
     * compares a {@link BigDecimal}: a foreign object, not a number
     */
    static boolean isPythonNumber(Object value) {
        return isLongValued(value)
            || value instanceof Double
            || value instanceof Float
            || value instanceof BigInteger;
    }

    private static boolean isLongValued(Object value) {
        return value instanceof Long
            || value instanceof Integer
            || value instanceof Boolean
            || value instanceof Short
            || value instanceof Byte;
    }

    /**
     * @param value A value {@link #isLongValued}
     * @return Its value, 1 and 0 for a bool
     */
    private static long longValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool.booleanValue() ? 1L : 0L;
        }
        return ((Number) value).longValue();
    }

    /**
     * @param number A value {@link #isPythonNumber}, not a NaN
     * @return The boxed forms of the same Python number, the number itself among them
     */
    static List<Object> numericAlternatives(Object number) {
        List<Object> alternatives = new ArrayList<>(12);
        if (isLongValued(number)) {
            addIntegralAlternatives(alternatives, longValue(number));
        } else if (number instanceof BigInteger big) {
            if (big.bitLength() < Long.SIZE) {
                addIntegralAlternatives(alternatives, big.longValue());
            } else {
                addBigIntegralAlternatives(alternatives, big);
            }
        } else {
            double value = ((Number) number).doubleValue();
            if (Double.isInfinite(value) || Math.rint(value) != value) {
                alternatives.add(value);
                if ((double) (float) value == value) {
                    alternatives.add((float) value);
                }
            } else if (value >= -TWO_POW_63 && value < TWO_POW_63) {
                addIntegralAlternatives(alternatives, (long) value);
            } else {
                addBigIntegralAlternatives(alternatives, exactDecimalOf(value).toBigIntegerExact());
            }
        }
        return alternatives;
    }

    private static void addIntegralAlternatives(List<Object> alternatives, long value) {
        alternatives.add(value);
        if (value == (int) value) {
            alternatives.add((int) value);
        }
        alternatives.add(BigInteger.valueOf(value));
        if (isExactDouble(value)) {
            alternatives.add((double) value);
        }
        if (value == 0L || value == 1L) {
            alternatives.add(value == 1L);
        }
        if (value == 0L) {
            alternatives.add(-0.0d);
        }
        if (value == (short) value) {
            alternatives.add((short) value);
        }
        if (value == (byte) value) {
            alternatives.add((byte) value);
        }
        if ((long) (float) value == value && value != Long.MAX_VALUE) {
            alternatives.add((float) value);
            if (value == 0L) {
                alternatives.add(-0.0f);
            }
        }
    }

    private static void addBigIntegralAlternatives(List<Object> alternatives, BigInteger value) {
        alternatives.add(value);
        double asDouble = value.doubleValue();
        if (Double.isFinite(asDouble) && exactDecimalOf(asDouble).toBigIntegerExact().equals(value)) {
            alternatives.add(asDouble);
            float asFloat = value.floatValue();
            if (Float.isFinite(asFloat) && (double) asFloat == asDouble) {
                alternatives.add(asFloat);
            }
        }
    }

    /**
     * @param value A long
     * @return Whether a double holds the long exactly: a long above 2^53 converts to the nearest double,
     * and {@code Long.MAX_VALUE} to 2^63, which converts back to {@code Long.MAX_VALUE}
     */
    private static boolean isExactDouble(long value) {
        return (long) (double) value == value && value != Long.MAX_VALUE;
    }

    /**
     * @param left A value {@link #isPythonNumber}
     * @param right A value {@link #isPythonNumber}
     * @return Whether Python holds the numbers equal: by their exact values, a NaN equal to none
     */
    static boolean numbersEqual(Object left, Object right) {
        if (isLongValued(left) && isLongValued(right)) {
            return longValue(left) == longValue(right);
        }
        boolean leftFloating = left instanceof Double || left instanceof Float;
        boolean rightFloating = right instanceof Double || right instanceof Float;
        if (leftFloating && rightFloating) {
            return ((Number) left).doubleValue() == ((Number) right).doubleValue();
        }
        BigDecimal leftDecimal = exactDecimal(left);
        BigDecimal rightDecimal = exactDecimal(right);
        return leftDecimal != null && rightDecimal != null && leftDecimal.compareTo(rightDecimal) == 0;
    }

    /**
     * @param number A value {@link #isPythonNumber}
     * @return Its exact value, or {@code null} for an infinity or a NaN
     */
    private static @Nullable BigDecimal exactDecimal(Object number) {
        if (number instanceof BigInteger big) {
            return new BigDecimal(big);
        }
        if (number instanceof Double || number instanceof Float) {
            double value = ((Number) number).doubleValue();
            return Double.isFinite(value) ? exactDecimalOf(value) : null;
        }
        return BigDecimal.valueOf(longValue(number));
    }

    /**
     * @param value A finite double
     * @return Its exact binary value, which a comparison needs: {@code BigDecimal.valueOf} takes the
     * shortest decimal that reads back as the double, {@code 1e23} for the double
     * {@code 99999999999999991611392}
     */
    @SuppressWarnings("java:S2111")
    private static BigDecimal exactDecimalOf(double value) {
        return new BigDecimal(value);
    }
}
