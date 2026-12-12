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
package io.micronaut.context.resolution;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.annotation.Prototype;
import jakarta.inject.Singleton;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

import java.util.concurrent.TimeUnit;

/**
 * The cost of a lookup through {@code getBeanAsync}, which runs the synchronous lookup on a virtual thread, against
 * the synchronous lookup itself: of a singleton already created, and of a prototype created by each lookup.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Measurement(iterations = 5, time = 500, timeUnit = TimeUnit.MILLISECONDS)
@Fork(value = 2, jvmArgsAppend = {"-Xms256m", "-Xmx256m", "-XX:+UseG1GC"})
@State(Scope.Benchmark)
public class AsyncLookupBenchmark {

    BeanContext context;

    @Setup
    public void setup() {
        context = ApplicationContext.run();
        context.getBean(CreatedSingleton.class);
    }

    @TearDown
    public void close() {
        context.close();
    }

    @Benchmark
    public Object singleton() {
        return context.getBean(CreatedSingleton.class);
    }

    @Benchmark
    public Object singletonAsync() {
        return context.getBeanAsync(CreatedSingleton.class).toCompletableFuture().join();
    }

    @Benchmark
    public Object prototype() {
        return context.getBean(CreatedPrototype.class);
    }

    @Benchmark
    public Object prototypeAsync() {
        return context.getBeanAsync(CreatedPrototype.class).toCompletableFuture().join();
    }

    @Singleton
    public static class CreatedSingleton {
    }

    @Prototype
    public static class CreatedPrototype {
    }
}
