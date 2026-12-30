package io.micronaut.http.client.sse;

import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.type.Argument;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.MediaType;
import io.micronaut.http.body.BodyElements;
import io.micronaut.http.client.exceptions.ReadTimeoutException;
import io.micronaut.http.sse.Event;
import io.micronaut.json.JsonMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * The read timeout that ends an event stream keeps or gets the service id of its client.
 */
class EventStreamsReadTimeoutTest {

    @Test
    void eventsReadAsPiecesKeepTheTimeoutOfTheClient() {
        ReadTimeoutException timeout = new ReadTimeoutException(true);
        timeout.setServiceId("headlines");
        BodyElements<ByteBuffer<?>> pieces = () -> CompletableFuture.failedStage(timeout);
        HttpResponse<BodyElements<Event<String>>> response = EventStreams.response(
            HttpResponse.ok(pieces).contentType(MediaType.TEXT_EVENT_STREAM_TYPE), Argument.STRING, 1024, JsonMapper::createDefault, null);

        ExecutionException failure = Assertions.assertThrows(ExecutionException.class,
            () -> response.body().next().toCompletableFuture().get(5, TimeUnit.SECONDS));
        Assertions.assertSame(timeout, failure.getCause());
    }

    @Test
    void aTimeoutThatNamesItsClientIsKept() {
        ReadTimeoutException timeout = new ReadTimeoutException(true);
        timeout.setServiceId("headlines");
        Assertions.assertSame(timeout, EventStreams.wrap(timeout, error -> {
            error.setServiceId("other");
            return error;
        }));
    }

    @Test
    @SuppressWarnings("deprecation")
    void aSharedTimeoutIsCopiedToNameItsClient() {
        ReadTimeoutException named = (ReadTimeoutException) EventStreams.wrap(ReadTimeoutException.BODY_TIMEOUT_EXCEPTION, error -> {
            error.setServiceId("headlines");
            return error;
        });
        Assertions.assertEquals("headlines", named.getServiceId());
        Assertions.assertTrue(named.isHeadersReceived());
        Assertions.assertNull(ReadTimeoutException.BODY_TIMEOUT_EXCEPTION.getServiceId());
    }
}
