package io.micronaut.core.async.propagation

import io.micronaut.core.propagation.PropagatedContext
import io.micronaut.core.propagation.PropagatedContextElement
import org.reactivestreams.Publisher
import org.reactivestreams.Subscriber
import org.reactivestreams.Subscription
import reactor.core.CorePublisher
import reactor.core.CoreSubscriber
import reactor.core.publisher.Flux
import reactor.core.publisher.Mono
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

import static io.micronaut.core.async.propagation.ReactorPropagation.addPropagatedContext

class ReactivePropagationSpec extends Specification {

    def "test context propagation on Publisher methods"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        ContextCapturingPublisher<Object> publisher = new ContextCapturingPublisher<>()
        Subscriber<Object> subscriber = new EmptySubscriber<Object>()

        when:
        outerContext.propagate(() -> {
            ReactivePropagation.propagate(innerContext, publisher).subscribe(subscriber)
            return null
        })

        then:
        publisher.capturedContext == innerContext
    }

    def "test context propagation on Subscriber methods directly"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        Publisher<Object> publisher = new CallAllSubscriberMethodInContext<>(outerContext)
        ContextCapturingSubscriber<Object> subscriber = new ContextCapturingSubscriber<>()

        when:
        publisher.subscribe(ReactivePropagation.propagate(innerContext, subscriber))

        then:
        subscriber.contextCapturedOnSubscribe == innerContext
        subscriber.contextsCapturedOnNext == [innerContext]
        subscriber.contextCapturedOnError == innerContext
        subscriber.contextCapturedOnComplete == innerContext
    }

    def "test context propagation on Subscriber methods via a propagated Publisher"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        Publisher<Object> publisher = new CallAllSubscriberMethodInContext<>(outerContext)
        ContextCapturingSubscriber<Object> subscriber = new ContextCapturingSubscriber<>()

        when:
        ReactivePropagation.propagate(innerContext, publisher).subscribe(subscriber)

        then:
        subscriber.contextCapturedOnSubscribe == innerContext
        subscriber.contextsCapturedOnNext == [innerContext]
        subscriber.contextCapturedOnError == innerContext
        subscriber.contextCapturedOnComplete == innerContext
    }

    def "test context propagation on CoreSubscriber methods via a propagated CorePublisher"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        Publisher<Object> publisher = new CallAllSubscriberMethodInContext<>(outerContext)
        ContextCapturingSubscriber<Object> subscriber = new ContextCapturingSubscriber<>()

        when:
        ReactivePropagation.propagate(innerContext, new CorePublisherAdapter<>(publisher))
                .subscribe(new CoreSubscriberAdapter<>(subscriber))

        then:
        subscriber.contextCapturedOnSubscribe == innerContext
        subscriber.contextsCapturedOnNext == [innerContext]
        subscriber.contextCapturedOnError == innerContext
        subscriber.contextCapturedOnComplete == innerContext
    }

    def "test context propagation on Subscriber methods via a propagated Mono"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        Publisher<Object> publisher = Mono.just('element').contextWrite { addPropagatedContext(it, outerContext) }
        ContextCapturingSubscriber<Object> subscriber = new ContextCapturingSubscriber<>()

        when:
        ReactivePropagation.propagate(innerContext, publisher).subscribe(subscriber)

        then:
        subscriber.contextCapturedOnSubscribe == innerContext

        when:
        subscriber.subscription.request(1)

        then:
        subscriber.contextsCapturedOnNext == [innerContext]
        subscriber.contextCapturedOnComplete == innerContext
    }

    def "test context propagation on Subscriber methods via a propagated Flux"() {
        given:
        PropagatedContext outerContext = PropagatedContext.empty()
        PropagatedContext innerContext = PropagatedContext.empty().plus(new PropagatedElement())
        Publisher<Object> publisher = Flux.just('one', 'two', 'three').contextWrite { addPropagatedContext(it, outerContext) }
        ContextCapturingSubscriber<Object> subscriber = new ContextCapturingSubscriber<>()

        when:
        ReactivePropagation.propagate(innerContext, publisher).subscribe(subscriber)

        then:
        subscriber.contextCapturedOnSubscribe == innerContext

        when:
        subscriber.subscription.request(3)

        then:
        subscriber.contextsCapturedOnNext == [innerContext, innerContext, innerContext]
        subscriber.contextCapturedOnComplete == innerContext
    }

    static class CallAllSubscriberMethodInContext<T> implements Publisher<T> {

        final PropagatedContext context

        CallAllSubscriberMethodInContext(PropagatedContext context) {
            this.context = context
        }

        @Override
        void subscribe(Subscriber<? super T> subscriber) {
            context.propagate(() -> {
                subscriber.onSubscribe(new RecordingSubscription())
                subscriber.onNext(null)
                subscriber.onError(null)
                subscriber.onComplete()
                return null
            })
        }
    }

    static class ContextCapturingPublisher<T> implements Publisher<T> {
        PropagatedContext capturedContext

        @Override
        void subscribe(Subscriber<? super T> subscriber) {
            capturedContext = PropagatedContext.getOrEmpty()
        }
    }

    static class ContextCapturingSubscriber<T> implements Subscriber<T> {
        Subscription subscription
        PropagatedContext contextCapturedOnSubscribe
        List<PropagatedContext> contextsCapturedOnNext = []
        PropagatedContext contextCapturedOnError
        PropagatedContext contextCapturedOnComplete

        @Override
        void onSubscribe(Subscription subscription) {
            this.subscription = subscription
            contextCapturedOnSubscribe = PropagatedContext.getOrEmpty()
        }

        @Override
        void onNext(T t) {
            contextsCapturedOnNext.add(PropagatedContext.getOrEmpty())
        }

        @Override
        void onError(Throwable throwable) {
            contextCapturedOnError = PropagatedContext.getOrEmpty()
        }

        @Override
        void onComplete() {
            contextCapturedOnComplete = PropagatedContext.getOrEmpty()
        }
    }

    static class CorePublisherAdapter<T> implements CorePublisher<T> {
        private final Publisher<T> delegate

        CorePublisherAdapter(Publisher<T> delegate) {
            this.delegate = delegate
        }

        @Override
        void subscribe(CoreSubscriber<? super T> subscriber) {
            delegate.subscribe(subscriber)
        }

        @Override
        void subscribe(Subscriber<? super T> s) {
            delegate.subscribe(s)
        }
    }

    static class CoreSubscriberAdapter<T> implements CoreSubscriber<T> {
        private final Subscriber<T> delegate

        CoreSubscriberAdapter(Subscriber<T> delegate) {
            this.delegate = delegate
        }

        @Override
        void onSubscribe(Subscription s) {
            delegate.onSubscribe(s)
        }

        @Override
        void onNext(T t) {
            delegate.onNext(t)
        }

        @Override
        void onError(Throwable t) {
            delegate.onError(t)
        }

        @Override
        void onComplete() {
            delegate.onComplete()
        }
    }

    static class EmptySubscriber<T> implements Subscriber<T> {

        @Override
        void onSubscribe(Subscription subscription) {
        }

        @Override
        void onNext(T t) {
        }

        @Override
        void onError(Throwable throwable) {
        }

        @Override
        void onComplete() {
        }
    }

    def "a subscriber that cancels a second subscription keeps the first"() {
        given:
        PropagatedContext context = PropagatedContext.empty().plus(new PropagatedElement())
        List<Subscription> handles = []
        Subscriber<Object> subscriber = new EmptySubscriber<Object>() {
            @Override
            void onSubscribe(Subscription s) {
                handles << s
            }
        }
        Subscriber<Object> propagating = ReactivePropagation.propagate(context, subscriber)
        RecordingSubscription first = new RecordingSubscription()
        RecordingSubscription second = new RecordingSubscription()

        when:
        propagating.onSubscribe(first)
        propagating.onSubscribe(second)
        // rule 2.5: the second subscription is cancelled, the first is still used
        handles[1].cancel()
        handles[0].request(3)

        then:
        handles.size() == 2
        second.cancelled
        second.requested == 0
        !first.cancelled
        first.requested == 3

        when:
        handles[0].cancel()

        then:
        first.cancelled
    }

    def "a null subscription is refused"() {
        given:
        Subscriber<Object> propagating = ReactivePropagation.propagate(PropagatedContext.empty(), new EmptySubscriber<Object>())

        when:
        propagating.onSubscribe(null)

        then:
        thrown(NullPointerException)
    }

    def "subscriptions that arrive at once each keep their own upstream"() {
        given:
        PropagatedContext context = PropagatedContext.empty().plus(new PropagatedElement())
        def pool = Executors.newFixedThreadPool(2)

        expect:
        (1..500).every {
            List<Subscription> handles = Collections.synchronizedList([])
            Subscriber<Object> propagating = ReactivePropagation.propagate(context, new EmptySubscriber<Object>() {
                @Override
                void onSubscribe(Subscription s) {
                    handles << s
                }
            })
            def first = new RecordingSubscription()
            def second = new RecordingSubscription()
            def start = new CountDownLatch(1)
            def a = pool.submit { start.await(); propagating.onSubscribe(first) }
            def b = pool.submit { start.await(); propagating.onSubscribe(second) }
            start.countDown()
            a.get()
            b.get()
            // cancelling every handle cancels each upstream exactly once
            handles.each { it.cancel() }
            handles.size() == 2 && first.cancels == 1 && second.cancels == 1
        }

        cleanup:
        pool.shutdownNow()
    }

    static class RecordingSubscription implements Subscription {
        long requested
        boolean cancelled
        int cancels

        @Override
        void request(long n) {
            requested += n
        }

        @Override
        synchronized void cancel() {
            cancelled = true
            cancels++
        }
    }

    static class PropagatedElement implements PropagatedContextElement {
    }
}
