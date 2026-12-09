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
package io.micronaut.python.annotation.processing.test;

/**
 * A Java caller of {@link GenericArrayCopying} and {@link GenericArrayPicking}, which assigns the result to the
 * array type it passed.
 */
public final class GenericArrayCopyingCaller {

    private GenericArrayCopyingCaller() {
    }

    /**
     * @param copying The copier
     * @param input The strings
     * @return The copy, as the String[] javac casts it to
     */
    public static String[] copyStrings(GenericArrayCopying copying, String[] input) {
        String[] copied = copying.copy(input);
        return copied;
    }

    /**
     * @param picking The picker
     * @param left The integers
     * @param right The doubles
     * @return The array picked, as the Number[] javac casts it to
     */
    public static Number[] secondNumbers(GenericArrayPicking picking, Integer[] left, Double[] right) {
        Number[] picked = picking.<Number>second(left, right);
        return picked;
    }

    /**
     * @param picking The picker
     * @param left The integers
     * @param right The doubles
     * @param written The double written into the first element of the array picked
     * @return The array picked, as the Number[] javac casts it to, once written to
     */
    public static Number[] secondNumbersWritten(GenericArrayPicking picking, Integer[] left, Double[] right, Double written) {
        Number[] picked = picking.<Number>second(left, right);
        picked[0] = written;
        return picked;
    }

    /**
     * @param picking The picker
     * @param left The integers
     * @param right The doubles
     * @return The array picked, as the Comparable[] javac casts it to
     */
    public static Comparable<?>[] secondComparables(GenericArrayPicking picking, Integer[] left, Double[] right) {
        Comparable<?>[] picked = picking.<Comparable<?>>second(left, right);
        return picked;
    }
}
