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
package io.micronaut.python.processing.staticcompile;

import io.micronaut.core.annotation.Experimental;
import io.micronaut.python.processing.diagnostic.PythonDiagnostic;

import org.jspecify.annotations.Nullable;

import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What the planner decided for a compilation: one decision per function, the bodies it lowered,
 * and the diagnostics for the explicit switches it could not honour.
 *
 * @param decisions   The decisions, in source order
 * @param bodies      The compiled bodies by {@link Ir.CompiledBody#key()}, in the order the planner lowered them
 * @param diagnostics The warnings (errors in strict mode) for explicit switches that are not honoured
 * @param trace       Whether the compiled bodies count their entries
 * @author Graeme Rocher
 * @since 5.3.0
 */
@Experimental
public record StaticCompilationPlan(List<StaticCompilationDecision> decisions,
                                    Map<String, Ir.CompiledBody> bodies,
                                    List<PythonDiagnostic> diagnostics,
                                    boolean trace) {

    /**
     * An empty plan.
     */
    public static final StaticCompilationPlan EMPTY = new StaticCompilationPlan(List.of(), Map.of(), List.of(), false);

    public StaticCompilationPlan {
        decisions = decisions == null ? List.of() : List.copyOf(decisions);
        // in the order the planner lowered the bodies: Map.copyOf iterates in an order salted per JVM, which
        // made the methods of a generated class change places from one build to the next
        bodies = bodies == null ? Map.of() : new IndexedBodiesMap(bodies);
        diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    /**
     * A plan without tracing.
     *
     * @param decisions   The decisions
     * @param bodies      The compiled bodies
     * @param diagnostics The diagnostics
     */
    public StaticCompilationPlan(List<StaticCompilationDecision> decisions, Map<String, Ir.CompiledBody> bodies, List<PythonDiagnostic> diagnostics) {
        this(decisions, bodies, diagnostics, false);
    }

    /**
     * A plan without compiled bodies.
     *
     * @param decisions   The decisions
     * @param diagnostics The diagnostics
     */
    public StaticCompilationPlan(List<StaticCompilationDecision> decisions, List<PythonDiagnostic> diagnostics) {
        this(decisions, Map.of(), diagnostics);
    }

    /**
     * @param trace Whether the compiled bodies count their entries
     * @return The plan with tracing set
     */
    public StaticCompilationPlan withTrace(boolean trace) {
        return new StaticCompilationPlan(decisions, bodies, diagnostics, trace);
    }

    /**
     * Whether a function is switched on for static compilation: the planner decided it and did not
     * exclude it. The mode alone does not say it, since a function no {@code CompileStatic} switches
     * on is excluded in modes {@code off} and {@code annotated}, and a switch can exclude a scope in
     * mode {@code all}.
     *
     * @param sourcePath    The path of the source declaring the function, or {@code null} to match any source
     * @param qualifiedName The name of the function as its decision spells it: {@code Class.method}
     * @return Whether the function is switched on
     */
    public boolean switchedOn(@Nullable String sourcePath, String qualifiedName) {
        for (StaticCompilationDecision decision : decisions) {
            if (decision.qualifiedName().equals(qualifiedName)
                && (sourcePath == null || decision.sourcePath() == null || sourcePath.equals(decision.sourcePath()))
                && decision.outcome() != StaticCompilationDecision.Outcome.EXCLUDED) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param className The generated class
     * @return Whether any method of the class is compiled
     */
    public boolean compilesAnyMethodOf(String className) {
        if (bodies instanceof IndexedBodiesMap indexed) {
            return indexed.byClass.containsKey(className);
        }
        String prefix = className + "#";
        for (String key : bodies.keySet()) {
            if (key.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * @param className The generated class
     * @return The compiled bodies of the class
     */
    public List<Ir.CompiledBody> bodiesOf(String className) {
        if (bodies instanceof IndexedBodiesMap indexed) {
            return indexed.byClass.getOrDefault(className, List.of());
        }
        List<Ir.CompiledBody> result = new ArrayList<>();
        for (Ir.CompiledBody body : bodies.values()) {
            if (body.className().equals(className)) {
                result.add(body);
            }
        }
        return result;
    }

    /**
     * @param bodies The compiled bodies
     * @return The bodies by key
     */
    public static Map<String, Ir.CompiledBody> byKey(List<Ir.CompiledBody> bodies) {
        Map<String, Ir.CompiledBody> map = new LinkedHashMap<>();
        for (Ir.CompiledBody body : bodies) {
            map.put(body.key(), body);
        }
        return map;
    }

    /**
     * @param className  The generated class
     * @param methodName The method
     * @return The compiled body of the method, or {@code null} when it is not compiled
     */
    public Ir.@Nullable CompiledBody body(String className, String methodName) {
        return bodies.get(Ir.CompiledBody.key(className, methodName));
    }

    private static final class IndexedBodiesMap extends AbstractMap<String, Ir.CompiledBody> {
        private final Map<String, Ir.CompiledBody> ordered;
        private final Map<String, List<Ir.CompiledBody>> byClass;

        IndexedBodiesMap(Map<String, Ir.CompiledBody> source) {
            Map<String, Ir.CompiledBody> orderedCopy = new LinkedHashMap<>(source);
            this.ordered = Collections.unmodifiableMap(orderedCopy);
            Map<String, List<Ir.CompiledBody>> grouped = new LinkedHashMap<>();
            for (Ir.CompiledBody body : orderedCopy.values()) {
                grouped.computeIfAbsent(body.className(), ignored -> new ArrayList<>()).add(body);
            }
            grouped.replaceAll((ignored, list) -> Collections.unmodifiableList(list));
            this.byClass = Collections.unmodifiableMap(grouped);
        }

        @Override
        public Set<Entry<String, Ir.CompiledBody>> entrySet() {
            return ordered.entrySet();
        }

        @Override
        public Ir.@Nullable CompiledBody get(Object key) {
            return ordered.get(key);
        }

        @Override
        public boolean containsKey(Object key) {
            return ordered.containsKey(key);
        }

        @Override
        public int size() {
            return ordered.size();
        }

        // the index by class is derived from the entries: two maps of the same entries are equal
        @Override
        public boolean equals(@Nullable Object o) {
            return o == this || o instanceof Map<?, ?> other && ordered.equals(other);
        }

        @Override
        public int hashCode() {
            return ordered.hashCode();
        }
    }
}
