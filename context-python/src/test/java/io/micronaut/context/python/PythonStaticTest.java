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

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.MathContext;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The helpers of compiled bodies answer what Python answers where Java would differ.
 */
final class PythonStaticTest {

    @Test
    void intOfAFloatTruncatesAndRaisesWherePythonDoes() {
        assertEquals(2, PythonStatic.toInt(2.9));
        assertEquals(-2, PythonStatic.toInt(-2.9));
        assertEquals(2, PythonStatic.toInt((Object) 2.9));
        assertThrows(IllegalArgumentException.class, () -> PythonStatic.toInt(Double.NaN));
        assertThrows(ArithmeticException.class, () -> PythonStatic.toInt(Double.POSITIVE_INFINITY));
        assertThrows(ArithmeticException.class, () -> PythonStatic.toInt(Double.NEGATIVE_INFINITY));
        assertThrows(ArithmeticException.class, () -> PythonStatic.toInt(1e300));
        assertEquals(12, PythonStatic.toInt("\u00a012 "));
    }

    @Test
    void tuplesRenderInParenthesesAndStayTuples() {
        List<Object> pair = PythonStatic.tuple(1L, "a");
        assertEquals("(1, 'a')", PythonStatic.repr(pair));
        assertEquals("(1,)", PythonStatic.repr(PythonStatic.tuple(1L)));
        assertEquals("()", PythonStatic.repr(PythonStatic.tuple()));
        assertEquals("[1, 'a']", PythonStatic.repr(PythonStatic.list(1L, "a")));
        assertEquals("(1, 2.5)", PythonStatic.repr(PythonStatic.copyOfTuple(List.of(1L, 2.5))));
        assertEquals("{'k': (1,)}", PythonStatic.repr(Map.of("k", PythonStatic.tuple(1L))));
        assertSame(pair, PythonStatic.copy(pair));
        assertEquals(List.of(1L, "a"), pair);
        assertThrows(UnsupportedOperationException.class, () -> pair.add(2L));
    }

    @Test
    void stripAndSplitUsePythonsWhitespace() {
        assertEquals("x", PythonStatic.strip("\u00a0x\u00a0"));
        assertEquals("x", PythonStatic.strip(" \t\u0085x\u3000\n"));
        assertEquals("", PythonStatic.strip("\u00a0"));
        assertEquals("a b", PythonStatic.strip("a b"));
        assertEquals(List.of("a", "b", "c"), PythonStatic.split("\u00a0a\u00a0b\u2003 c\u0085"));
        assertEquals(List.of(), PythonStatic.split(" \u00a0"));
        assertEquals(List.of("a", "b"), PythonStatic.split("a  b"));
    }

    @Test
    void recursiveContainersRenderWithPythonsMarkers() {
        List<Object> list = PythonStatic.list(1L);
        list.add(list);
        assertEquals("[1, [...]]", PythonStatic.repr(list));
        Map<Object, Object> map = PythonStatic.map("self", 1L);
        map.put("self", map);
        assertEquals("{'self': {...}}", PythonStatic.repr(map));
        List<Object> twice = PythonStatic.list(list, list);
        assertEquals("[[1, [...]], [1, [...]]]", PythonStatic.repr(twice));
        List<Object> shared = PythonStatic.list(1L);
        assertEquals("[[1], [1]]", PythonStatic.repr(PythonStatic.list(shared, shared)));
    }

    @Test
    void aTupleEqualsNoList() {
        List<Object> pair = PythonStatic.tuple(1L, 2L);
        List<Object> list = PythonStatic.list(1L, 2L);
        // (1, 2) in [[1, 2]] and [1, 2] in [(1, 2)] are False in Python
        assertFalse(PythonStatic.contains(PythonStatic.list(list), pair));
        assertFalse(PythonStatic.contains(PythonStatic.list(pair), list));
        assertTrue(PythonStatic.contains(PythonStatic.list(pair), PythonStatic.tuple(1L, 2L)));
        assertTrue(PythonStatic.contains(PythonStatic.list(list), PythonStatic.list(1L, 2L)));
        // nested: ([1],) in [((1,),)] is False, and so is a dict holding a tuple for one holding a list
        assertFalse(PythonStatic.contains(PythonStatic.list(PythonStatic.tuple(PythonStatic.tuple(1L))), PythonStatic.tuple(PythonStatic.list(1L))));
        assertFalse(PythonStatic.contains(PythonStatic.list(PythonStatic.map("k", pair)), PythonStatic.map("k", list)));
        assertTrue(PythonStatic.contains(PythonStatic.list(PythonStatic.map("k", pair)), PythonStatic.map("k", PythonStatic.tuple(1L, 2L))));
        assertTrue(PythonStatic.contains(PythonStatic.list("a", 1L), 1L));
        assertFalse(PythonStatic.contains(PythonStatic.list("a", 1L), "b"));
    }

    @Test
    void aListIsNoDictKeyNorSetElement() {
        Map<Object, Object> byPair = PythonStatic.map(PythonStatic.tuple(1L, 2L), "a");
        Set<Object> pairs = PythonStatic.set(PythonStatic.tuple(1L, 2L));
        assertEquals("a", PythonStatic.item(byPair, PythonStatic.tuple(1L, 2L)));
        assertTrue(PythonStatic.contains(pairs, PythonStatic.tuple(1L, 2L)));
        // Python raises TypeError: unhashable type: 'list', where Java would find the equal tuple
        var pair = PythonStatic.list(1L, 2L);
        var single = PythonStatic.list(1L);
        var nestedSet = PythonStatic.set(1L);
        var listOfLists = List.of(PythonStatic.list(1L));
        var tupleOfList = PythonStatic.tuple(PythonStatic.list(1L));
        assertThrows(ClassCastException.class, () -> PythonStatic.item(byPair, pair));
        assertThrows(ClassCastException.class, () -> PythonStatic.get(byPair, pair, "b"));
        assertThrows(ClassCastException.class, () -> PythonStatic.contains(byPair, pair));
        assertThrows(ClassCastException.class, () -> PythonStatic.contains(pairs, pair));
        assertThrows(ClassCastException.class, () -> PythonStatic.add(pairs, pair));
        assertThrows(ClassCastException.class, () -> PythonStatic.setItem(byPair, pair, "c"));
        assertThrows(ClassCastException.class, () -> PythonStatic.map(single, "a"));
        assertThrows(ClassCastException.class, () -> PythonStatic.set(nestedSet));
        assertThrows(ClassCastException.class, () -> PythonStatic.copyOfSet(listOfLists));
        assertThrows(ClassCastException.class, () -> PythonStatic.set(tupleOfList));
        assertEquals(1, pairs.size());
        assertEquals(1, byPair.size());
    }

    @Test
    void stringsAreQuotedAsReprQuotesThem() {
        // repr('a\x85\xa0​\U000e0001é😀 \x7f\x00　 \ud800') in Python 3.13
        assertEquals("'a\\x85\\xa0\\u200b\\ue000\\U000e0001é😀\\u2028\\x7f\\x00\\u3000 \\ud800'",
            PythonStatic.repr("a\u0085 ​󠀁é😀 \u007f\u0000　 \uD800"));
        assertEquals("'it\\'s \"x\"'", PythonStatic.repr("it's \"x\""));
        assertEquals("\"it's\"", PythonStatic.repr("it's"));
        assertEquals("'\\\\ \\n\\r\\t'", PythonStatic.repr("\\ \n\r\t"));
    }

    @Test
    void mixedLiteralsKeepEachElementsKind() {
        assertEquals("[1, 2.5]", PythonStatic.repr(PythonStatic.list(1L, 2.5)));
        assertEquals("[1.0, 2.5]", PythonStatic.repr(PythonStatic.list(1.0, 2.5)));
    }

    @Test
    void intDivisionIsCorrectlyRoundedBeyondTwoToTheFiftyThree() {
        long big = (1L << 53) + (1L << 40) + 1;
        // Python: (2**53 + 2**40 + 1) / 3 == 3002766255456256.5, where (double) big / 3 rounds twice
        double expected = 3002766255456256.5;
        assertEquals(expected, new BigDecimal(big).divide(new BigDecimal(3), MathContext.DECIMAL128).doubleValue());
        assertEquals(expected, PythonStatic.divide(big, 3));
        assertEquals(-expected, PythonStatic.divide(-big, 3));
        assertEquals(-expected, PythonStatic.divide(big, -3));
        assertEquals(1.0, PythonStatic.divide(Long.MAX_VALUE, Long.MAX_VALUE));
        assertEquals(9.223372036854776E18, PythonStatic.divide(Long.MIN_VALUE, -1));
        assertEquals(0.5, PythonStatic.divide(1, 2));
        assertEquals(-0.0, PythonStatic.divide(0, -5));
        assertThrows(ArithmeticException.class, () -> PythonStatic.divide(1L << 60, 0));
    }

    @Test
    void floatFloorDivisionDerivesTheQuotientFromTheRemainder() {
        // the values CPython answers, and GraalPy from 25.6, where floor(left / right) would differ
        assertEquals(9.0, PythonStatic.floorDiv(1.0, 0.1));
        assertEquals(-10.0, PythonStatic.floorDiv(1.0, -0.1));
        assertEquals(-1.0, PythonStatic.floorDiv(-1.0, Double.POSITIVE_INFINITY));
        assertEquals(0.0, PythonStatic.floorDiv(1.0, Double.POSITIVE_INFINITY));
        assertEquals(-0.0, PythonStatic.floorDiv(0.0, -5.0));
        assertEquals(-0.0, PythonStatic.floorDiv(-0.0, 5.0));
        assertEquals(3.0, PythonStatic.floorDiv(7.5, 2.0));
        assertEquals(-4.0, PythonStatic.floorDiv(-7.5, 2.0));
        assertTrue(Double.isNaN(PythonStatic.floorDiv(Double.POSITIVE_INFINITY, 2.0)));
        assertTrue(Double.isNaN(PythonStatic.floorDiv(Double.NaN, 2.0)));
        assertThrows(ArithmeticException.class, () -> PythonStatic.floorDiv(1.0, 0.0));
    }

    @Test
    void anIntAndAFloatCompareExactly() {
        long above = (1L << 53) + 1;
        double rounded = 9007199254740992.0;  // (double) above
        assertTrue(PythonStatic.compare(above, rounded) > 0);
        assertTrue(PythonStatic.compare(-above, -rounded) < 0);
        assertEquals(0.0, PythonStatic.compare(1L << 60, (double) (1L << 60)));
        assertEquals(0.0, PythonStatic.compare(0, -0.0));
        assertTrue(PythonStatic.compare(Long.MAX_VALUE, Double.POSITIVE_INFINITY) < 0);
        assertTrue(Double.isNaN(PythonStatic.compare(above, Double.NaN)));
        assertTrue(PythonStatic.compare(3, 2.5) > 0);
    }

    @Test
    void concatenatingNoneRaisesAsPythonDoes() {
        assertEquals("ab", PythonStatic.concat("a", "b"));
        IllegalStateException left = assertThrows(IllegalStateException.class, () -> PythonStatic.concat(null, "b"));
        assertTrue(left.getMessage().startsWith("TypeError"), left.getMessage());
        IllegalStateException right = assertThrows(IllegalStateException.class, () -> PythonStatic.concat("a", null));
        assertTrue(right.getMessage().startsWith("TypeError"), right.getMessage());
    }

    @Test
    void maxAndMinOfFloatsKeepTheEarlierArgumentAsPythonDoes() {
        assertEquals(1.0, PythonStatic.max(1.0, Double.NaN));
        assertTrue(Double.isNaN(PythonStatic.max(Double.NaN, 1.0)));
        assertEquals(1.0, PythonStatic.min(1.0, Double.NaN));
        assertEquals(Double.doubleToRawLongBits(-0.0), Double.doubleToRawLongBits(PythonStatic.max(-0.0, 0.0)));
        assertEquals(Double.doubleToRawLongBits(0.0), Double.doubleToRawLongBits(PythonStatic.min(0.0, -0.0)));
        assertEquals(2.5, PythonStatic.max(1.0, 2.5));
        assertEquals(1.0, PythonStatic.min(1.0, 2.5));
    }

    @Test
    void noneInAStringRaisesAsPythonDoes() {
        assertTrue(PythonStatic.contains("abc", "b"));
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> PythonStatic.contains("abc", null));
        assertTrue(error.getMessage().startsWith("TypeError"), error.getMessage());
        IllegalStateException intError = assertThrows(IllegalStateException.class, () -> PythonStatic.contains("123", 1));
        assertTrue(intError.getMessage().startsWith("TypeError"), intError.getMessage());
    }

    @Test
    void truthyHandlesBigNumbersAndArrays() {
        assertTrue(PythonStatic.truthy(new BigDecimal("1e-400")));
        assertFalse(PythonStatic.truthy(BigDecimal.ZERO));
        assertTrue(PythonStatic.truthy(BigInteger.ONE.shiftLeft(200)));
        assertFalse(PythonStatic.truthy(BigInteger.ZERO));
        assertFalse(PythonStatic.truthy(new byte[0]));
        assertTrue(PythonStatic.truthy(new byte[] { 1 }));
        assertFalse(PythonStatic.truthy(new Object[0]));
        assertTrue(PythonStatic.truthy(new Object[] { "a" }));
    }

    @Test
    void sameAndContainsCompareNumbersAndSetsAcrossJavaTypes() {
        assertTrue(PythonStatic.contains(List.of(1), 1L));
        assertTrue(PythonStatic.contains(List.of(1.0), 1L));
        assertTrue(PythonStatic.contains(List.of(true), 1L));
        assertTrue(PythonStatic.contains(Set.of(1), 1L));
        assertTrue(PythonStatic.contains(Map.of(1, "v"), 1L));
        assertEquals("v", PythonStatic.item(Map.of(1, "v"), 1L));
        assertTrue(PythonStatic.contains(List.of(Set.of(1)), Set.of(1L)));
        // GraalPy holds every NaN the same object: float('nan') in [float('nan')] is True there
        assertTrue(PythonStatic.contains(List.of(Double.NaN), Double.valueOf(Double.NaN)));
        assertTrue(PythonStatic.contains(List.of(List.of(Double.NaN)), List.of(Double.valueOf(Double.NaN))));
        assertFalse(PythonStatic.contains(List.of(1.0), Double.NaN));
    }

    @Test
    void dictsAndSetsStoreOneEntryForPythonEqualKeys() {
        Map<Object, Object> map = PythonStatic.map(1L, "long", true, "bool", 1.0, "float");
        assertEquals(Map.of(1L, "float"), map);
        PythonStatic.setItem(map, true, "assigned");
        assertEquals(1, map.size());
        assertEquals("assigned", PythonStatic.item(map, 1L));
        assertEquals("assigned", PythonStatic.get(map, 1.0, null));
        PythonStatic.put(map, BigInteger.ONE, "put");
        assertEquals(Map.of(1L, "put"), map);

        Map<Object, Object> javaMap = new HashMap<>(Map.of(1, "int"));
        PythonStatic.setItem(javaMap, 1L, "long");
        assertEquals(Map.of(1, "long"), javaMap);
        PythonStatic.setItem(javaMap, 0.0, "zero");
        PythonStatic.setItem(javaMap, -0.0, "negative zero");
        PythonStatic.setItem(javaMap, false, "false");
        assertEquals(Map.of(1, "long", 0.0, "false"), javaMap);
        assertTrue(PythonStatic.contains(javaMap, 0L));
        assertFalse(PythonStatic.contains(javaMap, 2L));
        assertTrue(PythonStatic.contains(Map.of(0.5f, "half"), 0.5));
        assertTrue(PythonStatic.contains(Map.of(Double.POSITIVE_INFINITY, "inf"), Float.POSITIVE_INFINITY));
        assertFalse(PythonStatic.contains(Map.of(0.1f, "tenth"), 0.1));

        Map<Object, Object> merged = PythonStatic.putAll(PythonStatic.map(1L, "a"), Map.of(true, "b"));
        assertEquals(Map.of(1L, "b"), merged);
        assertEquals(Map.of(1L, "b"), PythonStatic.copyOfMap(merged));

        Set<Object> set = PythonStatic.set(1L, true, 1.0, 2);
        assertEquals(Set.of(1L, 2), set);
        PythonStatic.add(set, 2L);
        PythonStatic.add(set, BigInteger.TWO);
        assertEquals(2, set.size());
        assertEquals(1, PythonStatic.copyOfSet(List.of(1, 1L, true)).size());
    }

    @Test
    void aNaNKeyFindsAnyNaNAsGraalPyDoes() {
        // GraalPy compares floats by value for is: {float('nan'): 1}[float('nan')] is 1, and
        // {float('nan'), float('nan')} has one element
        Double nan = Double.NaN;
        Double otherNan = Double.valueOf(Double.NaN);
        Double otherBits = Double.longBitsToDouble(0x7ff8000000000001L);
        Map<Object, Object> map = PythonStatic.map(nan, "nan");
        assertEquals("nan", PythonStatic.item(map, nan));
        assertEquals("nan", PythonStatic.item(map, otherNan));
        assertEquals("nan", PythonStatic.item(map, otherBits));
        assertEquals("nan", PythonStatic.item(map, Float.NaN));
        assertFalse(PythonStatic.contains(map, 1.0));
        PythonStatic.setItem(map, otherNan, "replaced");
        assertEquals(1, map.size());
        assertSame(nan, map.keySet().iterator().next());
        assertEquals("replaced", PythonStatic.get(map, Float.NaN, "default"));
        Set<Object> set = PythonStatic.set(nan, otherNan);
        assertEquals(1, set.size());
        assertTrue(PythonStatic.contains(set, Float.NaN));
        assertThrows(NoSuchElementException.class, () -> PythonStatic.item(PythonStatic.map(1.0, "one"), nan));
    }

    @Test
    void tupleKeysFindPythonEqualTuplesInEitherInsertionOrder() {
        // {(1,): 'int'}[(True,)] and [(1.0,)] are 'int', and assigning through either keeps the first key
        Map<Object, Object> byInt = PythonStatic.map(PythonStatic.tuple(1L), "int");
        assertEquals("int", PythonStatic.item(byInt, PythonStatic.tuple(true)));
        assertEquals("int", PythonStatic.item(byInt, PythonStatic.tuple(1.0)));
        PythonStatic.setItem(byInt, PythonStatic.tuple(true), "bool");
        PythonStatic.setItem(byInt, PythonStatic.tuple(1.0), "float");
        assertEquals(Map.of(List.of(1L), "float"), byInt);
        assertEquals(List.of(1L), byInt.keySet().iterator().next());

        Map<Object, Object> byBool = PythonStatic.map(PythonStatic.tuple(true), "bool");
        assertEquals("bool", PythonStatic.item(byBool, PythonStatic.tuple(1L)));
        assertEquals("bool", PythonStatic.get(byBool, PythonStatic.tuple(1.0), null));
        PythonStatic.setItem(byBool, PythonStatic.tuple(1L), "int");
        assertEquals(Map.of(List.of(true), "int"), byBool);

        Map<Object, Object> nested = PythonStatic.map(PythonStatic.tuple(PythonStatic.tuple(1L, "a"), 2.0), "nested");
        assertEquals("nested", PythonStatic.item(nested, PythonStatic.tuple(PythonStatic.tuple(1.0, "a"), 2L)));
        assertFalse(PythonStatic.contains(nested, PythonStatic.tuple(PythonStatic.tuple(1.0, "b"), 2L)));

        Set<Object> set = PythonStatic.set(PythonStatic.tuple(0L, 1L));
        assertTrue(PythonStatic.contains(set, PythonStatic.tuple(-0.0, true)));
        PythonStatic.add(set, PythonStatic.tuple(false, 1.0));
        assertEquals(1, set.size());

        // more forms than there are keys: the tuple keys are compared one by one
        Map<Object, Object> wide = PythonStatic.map(PythonStatic.tuple(1L, 2L, 3L, 4L, 5L, 6L), "wide");
        assertEquals("wide", PythonStatic.item(wide, PythonStatic.tuple(1.0, 2.0, 3.0, 4.0, 5.0, 6.0)));
        PythonStatic.setItem(wide, PythonStatic.tuple(true, 2.0, 3L, 4.0, 5L, 6.0), "replaced");
        assertEquals(Map.of(List.of(1L, 2L, 3L, 4L, 5L, 6L), "replaced"), wide);
    }

    @Test
    void tupleKeysFindEveryJavaFormOfANumberInEitherInsertionOrder() {
        // a Java call can return any boxed form of an int or a float: {(1,): 'v'}[(1,)] whichever form each 1 is
        for (Object javaForm : List.<Object>of(BigInteger.ONE, (short) 1, (byte) 1, 1, 1.0f)) {
            String form = javaForm.getClass().getName();
            Map<Object, Object> javaFirst = PythonStatic.map(PythonStatic.tuple(javaForm), "java");
            assertEquals("java", PythonStatic.item(javaFirst, PythonStatic.tuple(1L)), form);
            assertTrue(PythonStatic.contains(javaFirst, PythonStatic.tuple(true)), form);
            PythonStatic.setItem(javaFirst, PythonStatic.tuple(1L), "replaced");
            assertEquals(1, javaFirst.size(), form);
            assertSame(javaForm, ((List<?>) javaFirst.keySet().iterator().next()).getFirst(), form);
            assertEquals("replaced", PythonStatic.item(javaFirst, PythonStatic.tuple(1.0)), form);

            Map<Object, Object> longFirst = PythonStatic.map(PythonStatic.tuple(1L), "long");
            assertEquals("long", PythonStatic.item(longFirst, PythonStatic.tuple(javaForm)), form);
            PythonStatic.setItem(longFirst, PythonStatic.tuple(javaForm), "replaced");
            assertEquals(Map.of(List.of(1L), "replaced"), longFirst, form);
        }

        // tuples copied from Java collections
        Map<Object, Object> copied = PythonStatic.copyOfMap(
            Map.of(PythonStatic.copyOfTuple(List.of(BigInteger.ONE, (short) 2)), "copied"));
        assertEquals("copied", PythonStatic.item(copied, PythonStatic.tuple(1L, 2.0)));
        PythonStatic.setItem(copied, PythonStatic.tuple(true, 2L), "replaced");
        assertEquals(1, copied.size());
        assertEquals("replaced", PythonStatic.item(copied, PythonStatic.copyOfTuple(List.of(1.0f, (byte) 2))));
        Set<Object> copiedSet = PythonStatic.copyOfSet(
            List.of(PythonStatic.tuple(1.0f, BigInteger.TWO), PythonStatic.tuple(1L, 2L), PythonStatic.tuple(true, (short) 2)));
        assertEquals(1, copiedSet.size());
        Set<Object> longSet = PythonStatic.copyOfSet(List.of(PythonStatic.tuple(1L, 2L), PythonStatic.tuple(1.0f, BigInteger.TWO)));
        assertEquals(1, longSet.size());
        assertTrue(PythonStatic.contains(longSet, PythonStatic.tuple(1L, (byte) 2)));
    }

    @Test
    void tupleKeysOfALargeDictAreFoundByHashInEveryForm() {
        // more keys than forms: the forms of the tuple are looked up by hash, every one of them
        Map<Object, Object> many = new LinkedHashMap<>();
        for (int i = 0; i < 400; i++) {
            PythonStatic.setItem(many, PythonStatic.tuple((short) i, BigInteger.valueOf(i), (byte) 1), i);
        }
        assertEquals(400, many.size());
        assertEquals(5, PythonStatic.item(many, PythonStatic.tuple(5L, 5.0, true)));
        assertEquals(7, PythonStatic.item(many, PythonStatic.tuple(7, 7L, 1.0f)));
        assertFalse(PythonStatic.contains(many, PythonStatic.tuple(5L, 6L, 1L)));
        PythonStatic.setItem(many, PythonStatic.tuple(5.0, 5, 1L), "replaced");
        assertEquals(400, many.size());
        assertEquals("replaced", PythonStatic.item(many, PythonStatic.tuple((byte) 5, (short) 5, BigInteger.ONE)));
        List<?> kept = (List<?>) many.keySet().stream().skip(5).findFirst().orElseThrow();
        assertEquals(List.of((short) 5, BigInteger.valueOf(5), (byte) 1), kept);
    }

    @Test
    void javaSetsCompareAsPythonSetsInEitherOrder() {
        // Set.of(1, 1L) holds two Python-equal elements: it is Python's {1}, which is not {1, 2} and is {1}
        Set<Object> duplicated = Set.of(1, 1L);
        assertFalse(PythonStatic.contains(List.of(Set.of(1, 2)), duplicated));
        assertFalse(PythonStatic.contains(List.of(duplicated), Set.of(1, 2)));
        assertTrue(PythonStatic.contains(List.of(Set.of(1)), duplicated));
        assertTrue(PythonStatic.contains(List.of(duplicated), Set.of(true)));
        assertFalse(PythonStatic.contains(List.of(Set.of(1, 2, 3)), Set.of(1, 2)));
        assertFalse(PythonStatic.contains(List.of(Set.of(1, 2)), Set.of(1, 2, 3)));
    }

    @Test
    void membershipOfAKeyLeavesAnAccessOrderedMapAsItIs() {
        // a lookup of the value would move the key to the end, and fail the iterator walking the map
        Map<Object, Object> accessOrdered = new LinkedHashMap<>(16, 0.75f, true);
        accessOrdered.put(1L, "a");
        accessOrdered.put(2L, "b");
        Iterator<Object> keys = accessOrdered.keySet().iterator();
        assertEquals(1L, keys.next());
        assertTrue(PythonStatic.contains(accessOrdered, 1L));
        assertTrue(PythonStatic.contains(accessOrdered, true));
        assertEquals(2L, keys.next());
        assertEquals(List.of(1L, 2L), new ArrayList<>(accessOrdered.keySet()));
    }

    @Test
    void aJavaBigDecimalIsNoPythonNumberAndComparesWithEquals() {
        // GraalPy holds a java.math.BigDecimal a foreign object, not a number: BigDecimal("0.50") == 0.5 and
        // BigDecimal("0.50") == BigDecimal("0.5") are both False, and neither finds the other as a dict key
        BigDecimal stored = new BigDecimal("0.50");
        Map<Object, Object> decimalFirst = PythonStatic.map(stored, "decimal");
        assertFalse(PythonStatic.contains(decimalFirst, 0.5));
        assertFalse(PythonStatic.contains(decimalFirst, new BigDecimal("0.5")));
        assertEquals("decimal", PythonStatic.item(decimalFirst, new BigDecimal("0.50")));
        PythonStatic.setItem(decimalFirst, 0.5, "float");
        assertEquals(Map.of(stored, "decimal", 0.5, "float"), decimalFirst);

        Map<Object, Object> floatFirst = PythonStatic.map(0.5, "float");
        assertFalse(PythonStatic.contains(floatFirst, stored));
        PythonStatic.setItem(floatFirst, stored, "decimal");
        assertEquals(2, floatFirst.size());

        assertFalse(PythonStatic.contains(List.of(new BigDecimal("0.5")), 0.5));
        assertFalse(PythonStatic.contains(List.of(BigDecimal.ONE), 1L));
        assertTrue(PythonStatic.contains(List.of(BigDecimal.ONE), new BigDecimal("1")));
    }

    @Test
    void sortedJavaCollectionsMissWithoutComparingIncompatibleForms() {
        // a TreeMap compares a key with the stored ones and refuses an Integer among Longs
        TreeMap<Long, String> tree = new TreeMap<>(Map.of(1L, "one"));
        assertEquals("default", PythonStatic.get(tree, 2L, "default"));
        assertFalse(PythonStatic.contains(tree, 2L));
        assertEquals("one", PythonStatic.item(tree, true));
        assertEquals("one", PythonStatic.item(tree, 1.0));
        assertFalse(PythonStatic.contains(tree, Double.NaN));
        PythonStatic.setItem(tree, 2L, "two");
        assertEquals(Map.of(1L, "one", 2L, "two"), tree);

        TreeSet<Long> sorted = new TreeSet<>(Set.of(1L));
        assertFalse(PythonStatic.contains(sorted, 2L));
        PythonStatic.add(sorted, 2L);
        PythonStatic.add(sorted, 1.0);
        assertEquals(Set.of(1L, 2L), sorted);
        assertTrue(PythonStatic.contains(sorted, true));
    }

    @Test
    void hostNumbersOtherThanPythonNumbersCompareWithEquals() {
        AtomicInteger one = new AtomicInteger(1);
        assertFalse(PythonStatic.contains(List.of(one), true));
        assertFalse(PythonStatic.contains(List.of(true), one));
        assertFalse(PythonStatic.contains(List.of(1L), one));
        assertTrue(PythonStatic.contains(List.of(one), one));
        assertFalse(PythonStatic.contains(Map.of(1L, "v"), one));
        assertFalse(PythonStatic.contains(Map.of(one, "v"), 1L));
    }

    @Test
    void numericConversionsRejectOverflowAndNameTuplesCorrectly() {
        BigInteger huge = BigInteger.TEN.pow(400);
        assertThrows(ArithmeticException.class, () -> PythonStatic.toDouble(huge));
        assertThrows(ArithmeticException.class, () -> PythonStatic.toFloat((Object) huge));
        assertEquals(3L, PythonStatic.toInt(new BigDecimal("3.9")));
        assertThrows(ArithmeticException.class, () -> PythonStatic.toInt(new BigDecimal("1e30")));
        ClassCastException tupleError = assertThrows(ClassCastException.class, () -> PythonStatic.toInt(PythonStatic.tuple(1L)));
        assertTrue(tupleError.getMessage().endsWith("not tuple"), tupleError.getMessage());
    }

    @Test
    void veryLongLiteralsAreReadWithoutExhaustingTheStack() {
        // a backtracking matcher recursing once per digit group overflowed the stack on such literals
        String grouped = "1_".repeat(100_000) + "1";
        assertThrows(ArithmeticException.class, () -> PythonStatic.toInt(grouped));
        assertEquals(Double.POSITIVE_INFINITY, PythonStatic.toFloat(grouped));
        assertEquals(0.5, PythonStatic.toFloat("0." + "0".repeat(100_000) + "5e100000"), 0.0);
        assertEquals(1_000L, PythonStatic.toInt("1_000"));
        assertEquals(2.5e3, PythonStatic.toFloat("2_5.0e2"), 0.0);
        assertThrows(IllegalArgumentException.class, () -> PythonStatic.toInt("1__0"));
        assertThrows(IllegalArgumentException.class, () -> PythonStatic.toFloat("1_.5"));
    }
}
