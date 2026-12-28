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

import org.graalvm.polyglot.Context;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import static io.micronaut.context.python.PythonContextRuntime.PYTHON;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PythonCollectionViewsTest {

    private Context context;

    @BeforeEach
    void setUp() {
        context = Context.newBuilder(PYTHON).allowAllAccess(true).build();
        PythonContextRegistry.registerContext(context);
    }

    @AfterEach
    void tearDown() {
        PythonContextRegistry.unregisterContext(context);
        context.close();
    }

    @Test
    void listViewEnforcesBoundsAndWritesPythonNone() {
        Value pyList = context.eval(PYTHON, "['a']");
        PythonListView<String> view = new PythonListView<>(pyList, String.class);

        assertThrows(IndexOutOfBoundsException.class, () -> view.add(-1, "x"));
        assertThrows(IndexOutOfBoundsException.class, () -> view.add(5, "x"));
        assertThrows(IndexOutOfBoundsException.class, () -> view.remove(-1));
        assertThrows(IndexOutOfBoundsException.class, () -> view.remove(5));

        assertTrue(view.add(null));
        assertEquals("a", view.set(0, null));
        assertNull(view.get(0));
        assertNull(view.get(1));

        context.getBindings(PYTHON).putMember("xs", pyList);
        assertTrue(context.eval(PYTHON, "xs[0] is None and xs[1] is None").asBoolean());
        assertEquals(2, view.size());
        assertNull(view.remove(0));
        assertEquals(1, view.size());
    }

    @Test
    void mapViewSupportsMutationThroughViewsAndPythonNone() {
        Value pyDict = context.eval(PYTHON, "{'a': '1', 'b': '2'}");
        PythonMapView<String, String> view = new PythonMapView<>(pyDict, String.class, String.class);

        assertNull(view.put(null, null));
        assertTrue(view.containsKey(null));
        assertNull(view.get(null));
        context.getBindings(PYTHON).putMember("d", pyDict);
        assertTrue(context.eval(PYTHON, "None in d and d[None] is None").asBoolean());

        assertTrue(view.entrySet().contains(Map.entry("a", "1")));
        assertTrue(view.entrySet().remove(Map.entry("a", "1")));
        assertFalse(view.containsKey("a"));

        Iterator<Map.Entry<String, String>> it = view.entrySet().iterator();
        Map.Entry<String, String> last = null;
        while (it.hasNext()) {
            last = it.next();
            if ("b".equals(last.getKey())) {
                it.remove();
            }
        }
        assertFalse(view.containsKey("b"));
        // the last entry is the None key: removing it is legal once, and a second remove is not
        assertNotNull(last);
        assertNull(last.getKey());
        it.remove();
        assertFalse(view.containsKey(null));
        assertTrue(view.isEmpty());
        assertThrows(IllegalStateException.class, it::remove);
    }

    @Test
    void mapViewIteratorKeepsIteratingAfterRemovingTheCurrentEntry() {
        Value pyDict = context.eval(PYTHON, "{'a': '1', 'b': '2', 'c': '3'}");
        PythonMapView<String, String> view = new PythonMapView<>(pyDict, String.class, String.class);

        List<String> seen = new ArrayList<>();
        Iterator<Map.Entry<String, String>> it = view.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, String> entry = it.next();
            seen.add(entry.getKey());
            if ("a".equals(entry.getKey())) {
                it.remove();
            }
        }
        assertEquals(List.of("a", "b", "c"), seen);
        assertEquals(Map.of("b", "2", "c", "3"), new HashMap<>(view));

        assertTrue(view.keySet().removeIf("b"::equals));
        assertEquals(Map.of("c", "3"), new HashMap<>(view));
        assertTrue(view.entrySet().removeIf(entry -> "3".equals(entry.getValue())));
        assertTrue(view.isEmpty());
        context.getBindings(PYTHON).putMember("d", pyDict);
        assertTrue(context.eval(PYTHON, "d == {}").asBoolean());
    }

    @Test
    void mapViewIteratorSkipsEntriesRemovedMeanwhileAndSeesCurrentValues() {
        Value pyDict = context.eval(PYTHON, "{'a': '1', 'b': '2', 'c': '3'}");
        PythonMapView<String, String> view = new PythonMapView<>(pyDict, String.class, String.class);

        Iterator<Map.Entry<String, String>> it = view.entrySet().iterator();
        assertEquals("a", it.next().getKey());
        view.remove("b");
        view.put("c", "30");
        Map.Entry<String, String> next = it.next();
        assertEquals(Map.entry("c", "30"), next);
        assertFalse(it.hasNext());
        assertThrows(NoSuchElementException.class, it::next);
    }

    @Test
    void mapViewIteratorRechecksTheKeyHasNextFoundWhenNextReadsIt() {
        Value pyDict = context.eval(PYTHON, "{'a': '1', 'b': '2', 'c': '3'}");
        PythonMapView<String, String> view = new PythonMapView<>(pyDict, String.class, String.class);

        Iterator<Map.Entry<String, String>> it = view.entrySet().iterator();
        assertEquals("a", it.next().getKey());
        assertTrue(it.hasNext());
        view.remove("b");
        assertEquals(Map.entry("c", "3"), it.next());
        assertFalse(it.hasNext());

        Iterator<Map.Entry<String, String>> exhausted = view.entrySet().iterator();
        assertEquals("a", exhausted.next().getKey());
        assertTrue(exhausted.hasNext());
        view.remove("c");
        assertThrows(NoSuchElementException.class, exhausted::next);
        // the failed next returned no entry: the last one returned stays removable
        exhausted.remove();
        assertTrue(view.isEmpty());
    }

    @Test
    void aFailedNextLeavesNoEntryToRemove() {
        Value pyDict = context.eval(PYTHON, "{'a': object(), 'b': 2}");
        PythonMapView<String, Integer> view = new PythonMapView<>(pyDict, String.class, Integer.class);

        Iterator<Map.Entry<String, Integer>> it = view.entrySet().iterator();
        assertThrows(RuntimeException.class, it::next);
        assertThrows(IllegalStateException.class, it::remove);
        assertTrue(view.containsKey("a"));
        assertEquals(Map.entry("b", 2), it.next());
        it.remove();
        assertFalse(view.containsKey("b"));
        assertTrue(view.containsKey("a"));
    }

    @Test
    void listViewRemoveLeavesTheElementWhenItCannotBeConverted() {
        Value pyList = context.eval(PYTHON, "[1, object()]");
        PythonListView<Integer> view = new PythonListView<>(pyList, Integer.class);

        assertThrows(RuntimeException.class, () -> view.remove(1));
        assertEquals(2, view.size());
        assertEquals(1, view.remove(0));
        assertEquals(1, view.size());
    }
}
