/*
 * Copyright 2017-2022 original authors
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
package io.micronaut.http.server.netty;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.execution.DelayedExecutionFlow;
import io.micronaut.core.io.buffer.ReferenceCounted;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.ByteBody;
import io.micronaut.http.multipart.PartData;
import io.micronaut.http.netty.EventLoopFlow;
import io.micronaut.http.server.exceptions.InternalServerException;
import io.micronaut.http.server.netty.multipart.NettyCompletedFileUpload;
import io.micronaut.http.server.netty.multipart.NettyPartData;
import io.micronaut.web.router.RouteMatch;
import io.netty.channel.EventLoop;
import io.netty.handler.codec.http.multipart.FileUpload;
import org.reactivestreams.Publisher;
import org.reactivestreams.Subscriber;
import org.reactivestreams.Subscription;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.io.IOException;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;

/**
 * This class receives a stream of {@link MicronautHttpData} and splits it into individual streams
 * for each form field, and they can all be subscribed to and bound independently.
 *
 * @since 4.0.0
 * @author Jonas Konrad
 */
@Internal
public final class FormRouteCompleter implements Subscriber<Object> {
    private static final Logger LOG = LoggerFactory.getLogger(FormRouteCompleter.class);

    private final DelayedExecutionFlow<RouteMatch<?>> execute = DelayedExecutionFlow.create();
    private final EventLoop eventLoop;
    private final EventLoopFlow flow;
    private boolean executed;
    private final RouteMatch<?> routeMatch;
    private Subscription upstreamSubscription;
    private final Set<MicronautHttpData<?>> allData = new LinkedHashSet<>();
    private final Map<String, Claimant> claimants = new HashMap<>();
    private boolean upstreamDemanded = false;
    private boolean discarded = false;

    FormRouteCompleter(RouteMatch<?> routeMatch, EventLoop eventLoop) {
        this.flow = new EventLoopFlow(eventLoop);
        this.eventLoop = eventLoop;
        this.routeMatch = routeMatch;
    }

    public DelayedExecutionFlow<RouteMatch<?>> getExecute() {
        return execute;
    }

    @Override
    public void onSubscribe(Subscription s) {
        if (flow.executeNow(() -> onSubscribe0(s))) {
            onSubscribe0(s);
        }
    }

    private void onSubscribe0(Subscription s) {
        if (discarded) {
            s.cancel();
            return;
        }
        upstreamSubscription = s;
        upstreamDemanded = true;
        s.request(1);
    }

    @Override
    public void onNext(Object o) {
        if (flow.executeNow(() -> onNext0(o))) {
            onNext0(o);
        }
    }

    private void onNext0(Object o) {
        try {
            addData((MicronautHttpData<?>) o);
        } catch (Exception e) {
            upstreamSubscription.cancel();
            onError(e);
        }
    }

    @Override
    public void onComplete() {
        if (flow.executeNow(this::onComplete0)) {
            onComplete0();
        }
    }

    private void onComplete0() {
        for (Claimant claimant : claimants.values()) {
            claimant.sink.tryEmitComplete();
        }
        if (!executed) {
            executed = true;
            execute.complete(routeMatch);
        }
    }

    @Override
    public void onError(Throwable t) {
        if (flow.executeNow(() -> onError0(t))) {
            onError0(t);
        }
    }

    private void onError0(Throwable failure) {
        for (Claimant claimant : claimants.values()) {
            claimant.sink.tryEmitError(failure);
        }
        for (Object toDiscard : routeMatch.getVariableValues().values()) {
            if (toDiscard instanceof ReferenceCounted rc) {
                rc.release();
            }
            if (toDiscard instanceof io.netty.util.ReferenceCounted rc) {
                rc.release();
            }
            if (toDiscard instanceof NettyCompletedFileUpload fu) {
                fu.discard();
            }
        }
        executed = true;
        try {
            execute.completeExceptionally(failure);
        } catch (IllegalStateException ignored) {
        }
    }

    private void addData(MicronautHttpData<?> data) {
        allData.add(data);
        upstreamDemanded = false;

        String name = data.getName();
        // once discarded, nobody consumes the claimed fields any more
        Claimant claimant = discarded ? null : claimants.get(name);
        data.touch(claimant != null);
        if (claimant == null) {
            upstreamSubscription.request(1);
            return;
        }
        claimant.send(data);
        if (!executed && routeMatch.isFulfilled()) {
            executed = true;
            execute.complete(routeMatch);
        }
        if (executed) {
            if (!upstreamDemanded) {
                for (Claimant other : claimants.values()) {
                    if (other.demand > 0) {
                        upstreamDemanded = true;
                        upstreamSubscription.request(1);
                        break;
                    }
                }
            }
        } else {
            // while we still have unfulfilled parameters, request as much data as possible
            upstreamSubscription.request(1);
        }
    }

    private Claimant createClaimant(String name) {
        Claimant claimant = new Claimant();
        if (claimants.putIfAbsent(name, claimant) != null) {
            throw new IllegalStateException("Field already claimed");
        }
        return claimant;
    }

    /**
     * Claim all fields of the given name. In the returned publisher, each
     * {@link MicronautHttpData} may appear multiple times if there is new data.
     *
     * @param name The field name
     * @return The publisher of data with this field name
     */
    public Flux<? extends MicronautHttpData<?>> claimFieldsRaw(String name) {
        return createClaimant(name).flux();
    }

    /**
     * Claim all fields of the given name. When a new field of the name is seen,
     * {@code fieldFactory} is called with that field and a publisher that gets the
     * {@link PartData} every time there is new data for the field.
     *
     * @param name The field name
     * @param fieldFactory The factory to call when a new field is seen
     * @return A publisher of the objects returned by the factory
     * @param <R> The return type of the factory
     */
    public <R> Flux<R> claimFields(String name, BiFunction<? super MicronautHttpData<?>, ? super Flux<PartData>, R> fieldFactory) {
        FieldSplitter<R> proc = new FieldSplitter<>(fieldFactory);
        Claimant claimant = createClaimant(name);
        claimant.splitter = proc;
        claimant.flux().subscribe(proc);
        return proc.outer.asFlux();
    }

    /**
     * Claim all fields of the given name. The returned publisher will only contain fields that are
     * {@link MicronautHttpData#isCompleted() completed}.
     *
     * @param name The field name
     * @return The publisher of the complete fields
     */
    public Flux<? extends MicronautHttpData<?>> claimFieldsComplete(String name) {
        Claimant claimant = createClaimant(name);
        claimant.skipUnfinished = true;
        return claimant.flux();
    }

    public boolean isClaimed(String name) {
        return claimants.containsKey(name);
    }

    /**
     * Discard the claimed fields. This is called when the route fails before it returns, so the
     * fields it claimed will not be consumed. The rest of the body is discarded, so that the
     * connection does not stall on it.
     */
    public void discard() {
        // can't use serializer here
        if (!eventLoop.inEventLoop()) {
            eventLoop.execute(this::discard);
            return;
        }
        if (discarded) {
            return;
        }
        discarded = true;
        // upstreamSubscription can be null if onSubscribe is delayed, it is cancelled then
        if (upstreamSubscription != null) {
            upstreamSubscription.cancel();
        }
        for (Claimant claimant : claimants.values()) {
            claimant.discard();
        }
    }

    /**
     * Discard the claimed fields if none of them has a subscriber. This is called once the
     * response has been written: a route that returned without subscribing to the fields it
     * claimed would otherwise leave them buffered and the connection stalled. If the route
     * subscribed to one of the fields, the form is left alone.
     */
    public void discardIfUnsubscribed() {
        // can't use serializer here
        if (!eventLoop.inEventLoop()) {
            eventLoop.execute(this::discardIfUnsubscribed);
            return;
        }
        if (discarded) {
            return;
        }
        for (Claimant claimant : claimants.values()) {
            if (claimant.isSubscribed()) {
                return;
            }
        }
        discard();
    }

    public void release() {
        for (MicronautHttpData<?> data : allData) {
            data.release();
        }
    }

    public Map<String, Object> asMap(Charset defaultCharset) {
        return toMap(defaultCharset, allData);
    }

    public static Map<String, Object> toMap(Charset charset, Collection<? extends MicronautHttpData<?>> dataList) {
        Map<String, Object> singleMap = CollectionUtils.newLinkedHashMap(dataList.size());
        Map<String, List<Object>> multiMap = new LinkedHashMap<>();
        for (MicronautHttpData<?> data : dataList) {
            String key = data.getName();
            String newValue;
            try {
                newValue = data.getString(charset);
            } catch (IOException e) {
                throw new InternalServerException("Error retrieving or decoding the value for: " + data.getName());
            }
            List<Object> multi = multiMap.get(key);
            if (multi != null) {
                multi.add(newValue);
            } else {
                Object existing = singleMap.put(key, newValue);
                if (existing != null) {
                    List<Object> combined = new ArrayList<>(2);
                    combined.add(existing);
                    combined.add(newValue);
                    singleMap.put(key, combined);
                    multiMap.put(key, combined);
                }
            }
        }
        return singleMap;
    }

    private class Claimant  {
        private final Sinks.Many<MicronautHttpData<?>> sink = Sinks.many().unicast().onBackpressureBuffer();
        private long demand;
        private MicronautHttpData<?> last;
        /**
         * The data whose reference this claimant retained but has not handed to a subscriber
         * yet. Whoever takes it out of here, on any thread, owns the release.
         */
        private final AtomicReference<MicronautHttpData<?>> pending = new AtomicReference<>();
        private volatile boolean cancelled;
        private boolean skipUnfinished = false;
        private FieldSplitter<?> splitter;

        public Flux<MicronautHttpData<?>> flux() {
            return sink.asFlux()
                .doOnRequest(this::request)
                .doOnTerminate(this::releaseNotForwarded)
                .doOnCancel(this::cancelled);
        }

        private void request(long n) {
            // can't use serializer here
            if (!eventLoop.inEventLoop()) {
                eventLoop.execute(() -> request(n));
                return;
            }

            long newDemand = demand + n;
            if (newDemand < demand) {
                newDemand = Long.MAX_VALUE;
            }
            demand = newDemand;
            if (newDemand > 0) {
                // upstreamSubscription can be null if onSubscribe is delayed
                if (!upstreamDemanded && upstreamSubscription != null) {
                    upstreamDemanded = true;
                    upstreamSubscription.request(1);
                }
            }
        }

        public void send(MicronautHttpData<?> data) {
            if (last != data) {
                // take ownership for this claimant. FormRouteCompleter also keeps ownership for asMap
                data.retain();
                last = data;
                pending.set(data);
            }

            if (skipUnfinished && !data.isCompleted()) {
                // a cancel before the set above found nothing to release, so look again
                if (cancelled) {
                    releaseNotForwarded();
                }
                return;
            }
            // the subscriber gets the reference, or it is released below. Cancel can be called by
            // the emitNext call, so it must not find the reference in pending then.
            MicronautHttpData<?> unsent = pending.getAndSet(null);
            if (cancelled) {
                // the subscriber is gone: do not emit, and release what cancel did not take
                if (unsent != null) {
                    unsent.release();
                }
                return;
            }

            demand--;
            if (sink.tryEmitNext(data) != Sinks.EmitResult.OK) {
                if (LOG.isDebugEnabled()) {
                    LOG.debug("Failed to emit data for field {}", data.getName());
                }
                if (unsent != null) {
                    unsent.release();
                }
            }
        }

        private void cancelled() {
            // any thread: the flag is set before pending is taken, and send reads it after setting
            // pending, so one of the two sees the other. getAndSet makes the release happen once.
            cancelled = true;
            releaseNotForwarded();
        }

        void releaseNotForwarded() {
            MicronautHttpData<?> data = pending.getAndSet(null);
            if (data != null) {
                data.release();
            }
        }

        boolean isSubscribed() {
            if (splitter != null) {
                // the FieldSplitter itself is always subscribed, look at the field it emitted
                return splitter.isSubscribed();
            }
            return sink.currentSubscriberCount() > 0;
        }

        void discard() {
            if (splitter != null) {
                // the FieldSplitter is subscribed, it releases the data of its fields
                splitter.discard();
            } else {
                // if nobody subscribed, release the data that was already sent. If there is a
                // subscriber, this subscription is rejected and the subscriber gets the error
                sink.asFlux().subscribe(new RawDiscardingSubscriber(skipUnfinished));
            }
            sink.tryEmitError(ByteBody.BodyDiscardedException.create());
            releaseNotForwarded();
        }
    }

    /**
     * Releases the data of a raw claimant that the route did not subscribe to.
     */
    private static final class RawDiscardingSubscriber implements Subscriber<MicronautHttpData<?>> {
        private final boolean complete;
        private MicronautHttpData<?> last;

        RawDiscardingSubscriber(boolean complete) {
            this.complete = complete;
        }

        @Override
        public void onSubscribe(Subscription s) {
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(MicronautHttpData<?> data) {
            if (!complete) {
                // each emission of incomplete data corresponds to one chunk
                MicronautHttpData<?>.Chunk chunk = data.pollChunk();
                if (chunk != null) {
                    chunk.claim().release();
                }
            }
            if (data != last) {
                // the ownership the claimant took
                data.release();
                last = data;
            }
        }

        @Override
        public void onError(Throwable t) {
            // expected, the field was discarded
        }

        @Override
        public void onComplete() {
        }
    }

    private static class FieldSplitter<R> implements Subscriber<MicronautHttpData<?>> {
        final BiFunction<? super MicronautHttpData<?>, ? super Flux<PartData>, R> fieldFactory;

        Subscription upstream;
        final Sinks.Many<R> outer = Sinks.many().unicast().onBackpressureBuffer();
        MicronautHttpData<?> currentData = null;

        Sinks.Many<PartData> innerSink;
        R currentField;
        boolean firstInner = true;
        boolean discarded = false;

        FieldSplitter(BiFunction<? super MicronautHttpData<?>, ? super Flux<PartData>, R> fieldFactory) {
            this.fieldFactory = fieldFactory;
        }

        @Override
        public void onSubscribe(Subscription s) {
            upstream = s;
            s.request(1);
        }

        boolean isSubscribed() {
            Sinks.Many<PartData> inner = innerSink;
            return inner != null ? inner.currentSubscriberCount() > 0 : outer.currentSubscriberCount() > 0;
        }

        /**
         * Release the data of the fields that the route did not consume.
         */
        void discard() {
            discarded = true;
            if (currentField instanceof Publisher<?> field) {
                // release the data that is already buffered. If the field was subscribed to, this
                // subscription is rejected and the existing subscriber gets the error instead
                field.subscribe(new DiscardingSubscriber());
            }
            if (upstream != null) {
                upstream.request(Long.MAX_VALUE);
            }
        }

        @Override
        public void onNext(MicronautHttpData<?> data) {
            if (discarded) {
                if (data != currentData) {
                    if (innerSink != null) {
                        innerSink.tryEmitComplete();
                        innerSink = null;
                    }
                    currentData = data;
                    // nobody consumes this field, give up the ownership the claimant took
                    data.release();
                }
                MicronautHttpData<?>.Chunk chunk = data.pollChunk();
                if (chunk != null) {
                    chunk.claim().release();
                }
                return;
            }
            if (data != currentData) {
                if (innerSink != null) {
                    innerSink.tryEmitComplete();
                }

                currentData = data;
                innerSink = Sinks.many().unicast().onBackpressureBuffer();
                firstInner = true;
                currentField = fieldFactory.apply(data, innerSink.asFlux().doOnRequest(n -> {
                    if (firstInner) {
                        firstInner = false;
                        if (n != Long.MAX_VALUE) {
                            n--;
                        }
                    }
                    if (n != 0) {
                        upstream.request(n);
                    }
                }));
                outer.tryEmitNext(currentField);
            }
            MicronautHttpData<?>.Chunk chunk = data.pollChunk();
            if (chunk == null) {
                upstream.request(1);
            } else {
                NettyPartData part = new NettyPartData(() -> {
                    if (data instanceof FileUpload fileUpload) {
                        return Optional.of(MediaType.of(fileUpload.getContentType()));
                    } else {
                        return Optional.empty();
                    }
                }, chunk::claim);
                innerSink.tryEmitNext(part);
            }
        }

        @Override
        public void onError(Throwable t) {
            outer.tryEmitError(t);
            if (innerSink != null) {
                innerSink.tryEmitError(t);
            }
        }

        @Override
        public void onComplete() {
            outer.tryEmitComplete();
            if (innerSink != null) {
                innerSink.tryEmitComplete();
            }
        }
    }

    /**
     * Reads a field that the route did not consume, and releases its data.
     */
    private static final class DiscardingSubscriber implements Subscriber<Object> {
        @Override
        public void onSubscribe(Subscription s) {
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(Object o) {
            if (o instanceof NettyPartData part) {
                part.getByteBuf().release();
            }
        }

        @Override
        public void onError(Throwable t) {
            // expected, the field was discarded
        }

        @Override
        public void onComplete() {
        }
    }
}
