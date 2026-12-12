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

import io.micronaut.core.annotation.Internal;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * What the build puts around places of a source before JavaScript is emitted from it. Each is put in on the line of
 * its place, so every line stays the line it was.
 *
 * <p>Several may start or end at one place, and one may be inside another. Where they start together, the one that
 * reaches further is the outer one and is opened first; where they end together, the one that began later is the
 * inner one and is closed first. Of two around the same text, the one of the lower rank is the outer.</p>
 */
@Internal
final class SourceWraps {

    private SourceWraps() {
    }

    /**
     * @param text The text of a source
     * @param wraps What to put around places of it, each by the offsets of the text as it is given
     * @return The text with everything put in
     */
    static String apply(String text, List<Wrap> wraps) {
        if (wraps.isEmpty()) {
            return text;
        }
        // what ends at a place comes before what starts there, and between them what holds no text at all
        List<Wrap> closing = new ArrayList<>(wraps.stream().filter(wrap -> wrap.end() > wrap.start()).toList());
        closing.sort(Comparator.comparingInt(Wrap::end).thenComparing(Comparator.comparingInt(Wrap::start).reversed())
            .thenComparing(Comparator.comparingInt(Wrap::rank).reversed()));
        List<Wrap> empty = new ArrayList<>(wraps.stream().filter(wrap -> wrap.end() == wrap.start()).toList());
        empty.sort(Comparator.comparingInt(Wrap::start).thenComparingInt(Wrap::rank));
        List<Wrap> opening = new ArrayList<>(closing);
        opening.sort(Comparator.comparingInt(Wrap::start).thenComparing(Comparator.comparingInt(Wrap::end).reversed()).thenComparingInt(Wrap::rank));
        StringBuilder out = new StringBuilder(text.length() + wraps.size() * 48);
        int close = 0;
        int point = 0;
        int open = 0;
        for (int offset = 0; offset <= text.length(); offset++) {
            while (close < closing.size() && closing.get(close).end() == offset) {
                out.append(closing.get(close++).suffix());
            }
            while (point < empty.size() && empty.get(point).start() == offset) {
                Wrap wrap = empty.get(point++);
                out.append(wrap.prefix()).append(wrap.suffix());
            }
            while (open < opening.size() && opening.get(open).start() == offset) {
                out.append(opening.get(open++).prefix());
            }
            if (offset < text.length()) {
                out.append(text.charAt(offset));
            }
        }
        return out.toString();
    }

    /**
     * Something put around a place of a source.
     *
     * @param start Where the place starts
     * @param end Where it ends, which is where it starts if it holds no text
     * @param prefix What is put before it
     * @param suffix What is put after it
     * @param rank Which of two around the same text is the outer: the one of the lower rank
     */
    record Wrap(int start, int end, String prefix, String suffix, int rank) {
    }
}
