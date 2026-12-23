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

    private boolean measured;
    private long cpu;
    private long allocated;

    static void observe(Thread eventLoop) {
        thread = eventLoop.threadId();
    }

    @Override
    public String getDescription() {
        return "The processor time and the allocation of the event loop";
    }

    @Override
    public void beforeIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams) {
        // the first iteration begins before the set-up of the benchmark, which starts the event loop
        measured = thread != -1;
        if (!measured) {
            return;
        }
        allocated = THREADS.getThreadAllocatedBytes(thread);
        cpu = THREADS.getThreadCpuTime(thread);
    }

    @Override
    public Collection<? extends Result> afterIteration(BenchmarkParams benchmarkParams, IterationParams iterationParams, IterationResult result) {
        if (!measured) {
            return List.of();
        }
        double operations = result.getMetadata().getAllOps();
        double cpuTime = THREADS.getThreadCpuTime(thread) - cpu;
        double bytes = THREADS.getThreadAllocatedBytes(thread) - allocated;
        return List.of(
            new ScalarResult("loop.cpu", cpuTime / operations, "ns/op", AggregationPolicy.AVG),
            new ScalarResult("loop.alloc", bytes / operations, "B/op", AggregationPolicy.AVG));
    }
}
