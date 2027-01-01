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
package io.micronaut.typescript.benchmark;

import com.sun.management.ThreadMXBean;
import org.jspecify.annotations.Nullable;
import org.openjdk.jmh.infra.BenchmarkParams;
import org.openjdk.jmh.infra.IterationParams;
import org.openjdk.jmh.profile.InternalProfiler;
import org.openjdk.jmh.results.AggregationPolicy;
import org.openjdk.jmh.results.IterationResult;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.ScalarResult;

import java.lang.management.ManagementFactory;
import java.util.Collection;
import java.util.List;

/**
 * What an exchange of {@link JsonRouteBenchmark} costs the event loop: the time its thread was on a processor, and the
 * bytes it allocated. The time JMH reports is the time that passed, which on a machine that does something else as
 * well has the time the event loop waited for a processor in it. What the compiler does in its own threads is in
 * neither.
 *
 * <pre>
 * ./gradlew :benchmarks:jmh -Pmicronaut.typescript.provision -Pjmh.includes=io.micronaut.typescript.benchmark.JsonRouteBenchmark \
 *     -Pjmh.benchmarkParameters='route=BASELINE,JSON' -Pjmh.profilers=io.micronaut.typescript.benchmark.EventLoopProfiler
 * </pre>
 */
public final class EventLoopProfiler implements InternalProfiler {

    private static final ThreadMXBean THREADS = (ThreadMXBean) ManagementFactory.getThreadMXBean();

    // the thread of the event loop, which the benchmark sets
    private static volatile long thread = -1;
    // what the thread had used as the benchmark ended, which closes the event loop before JMH ends the last iteration
    private static volatile @Nullable Usage last;

    private @Nullable Usage first;

    static void observe(Thread eventLoop) {
        last = null;
        thread = eventLoop.threadId();
    }

    /**
     * Takes what the event loop has used, for the last iteration. To be called before the event loop is given
     * anything to do that is no exchange, as closing it is.
     */
    static void finish() {
        last = Usage.of(thread);
    }

    @Override
    public String getDescription() {
        return "The processor time and the allocation of the event loop";
    }

    @Override
    public void beforeIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams) {
        // the first iteration begins before the set-up of the benchmark, which starts the event loop
        first = Usage.of(thread);
    }

    @Override
    public Collection<? extends Result> afterIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams, IterationResult result) {
        Usage from = first;
        Usage ended = last;
        Usage to = ended == null ? Usage.of(thread) : ended;
        if (from == null || to == null) {
            return List.of();
        }
        double operations = result.getMetadata().getAllOps();
        return List.of(
            new ScalarResult("loop.cpu", (to.cpu - from.cpu) / operations, "ns/op", AggregationPolicy.AVG),
            new ScalarResult("loop.alloc", (to.allocated - from.allocated) / operations, "B/op", AggregationPolicy.AVG));
    }

    /**
     * What a thread has used since it started.
     *
     * @param cpu The time it was on a processor, in nanoseconds
     * @param allocated The bytes it allocated
     */
    private record Usage(long cpu, long allocated) {

        // null for a thread that does not run, or whose use the virtual machine does not tell
        static @Nullable Usage of(long thread) {
            if (thread == -1) {
                return null;
            }
            long allocated = THREADS.getThreadAllocatedBytes(thread);
            long cpu = THREADS.getThreadCpuTime(thread);
            return allocated < 0 || cpu < 0 ? null : new Usage(cpu, allocated);
        }
    }
}
