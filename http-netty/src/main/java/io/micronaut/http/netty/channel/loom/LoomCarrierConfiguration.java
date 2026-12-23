/*
 * Copyright 2017-2025 original authors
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
package io.micronaut.http.netty.channel.loom;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.core.annotation.Experimental;
import io.micronaut.core.bind.annotation.Bindable;

import java.time.Duration;

/**
 * Configuration properties for the netty-based virtual thread scheduler. These properties are
 * experimental and subject to change as the scheduler evolves, even in patch releases.
 * <p>
 * The virtual threads that run on an event loop share its carrier thread with its IO and are
 * scheduled cooperatively. The time slices below are only checked between continuations, and work spilling
 * only moves new virtual threads to other event loops. A continuation that does CPU-bound work for
 * a long time, or that blocks while pinned to its carrier, therefore stalls everything else on that
 * event loop (the IO of all its connections, its tasks and timeouts, and the other virtual threads
 * queued on it) until it gives up the carrier. Such work should run on a separate executor.
 *
 * @param timeSliceLatency        Time slice size in latency mode.
 * @param timeSliceThroughput     Time slice size in throughput mode.
 * @param fifoSwitchTime          Number of nanoseconds between switching between continuation FILO and FIFO modes.
 * @param taskFifoThreshold       Oldest enqueued continuation must be this old before execution can switch to FIFO mode.
 * @param blockTime               Maximum blocking wait time.
 * @param throughputModeThreshold Maximum number of queued tasks before entering throughput mode.
 * @param workSpillThreshold      Maximum number of threads per event loop before work spilling should kick in.
 * @param workSpillMinQueueAge    Only spill work to another event loop once the oldest continuation queued on
 *                                this event loop has waited at least this long, i.e. when this event loop is
 *                                falling behind. Short bursts of new threads under balanced load then stay on
 *                                their event loop instead of being moved to another carrier. {@code 0}
 *                                disables this check (since 5.3.0).
 * @param normalWarmupTasks       Number of tasks that should run on the normal FJP to initialize e.g. the Poller before
 *                                switching to the netty scheduler
 * @since 4.9.0
 * @author Jonas Konrad
 */
@Experimental
@ConfigurationProperties("micronaut.netty.loom-carrier")
public record LoomCarrierConfiguration(
    @Bindable(defaultValue = "500us")
    Duration timeSliceLatency,
    @Bindable(defaultValue = "5ms")
    Duration timeSliceThroughput,
    @Bindable(defaultValue = "1ms")
    Duration fifoSwitchTime,
    @Bindable(defaultValue = "5ms")
    Duration taskFifoThreshold,
    @Bindable(defaultValue = "1s")
    Duration blockTime,
    @Bindable(defaultValue = "10")
    int throughputModeThreshold,
    @Bindable(defaultValue = "2")
    int workSpillThreshold,
    @Bindable(defaultValue = "5ms")
    Duration workSpillMinQueueAge,
    @Bindable(defaultValue = "100")
    int normalWarmupTasks
) {
}
