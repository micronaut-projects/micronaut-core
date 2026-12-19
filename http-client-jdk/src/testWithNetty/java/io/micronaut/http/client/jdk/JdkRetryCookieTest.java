package io.micronaut.http.client.jdk;

import io.micronaut.context.ApplicationContext;
import io.micronaut.context.annotation.Requires;
import io.micronaut.http.HttpHeaders;
import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpResponse;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.HttpVersion;
import io.micronaut.http.MediaType;
import io.micronaut.http.MutableHttpRequest;
import io.micronaut.http.annotation.ClientFilter;
import io.micronaut.http.annotation.Controller;
import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.RequestFilter;
import io.micronaut.http.client.HttpVersionSelection;
import io.micronaut.http.client.netty.NettyClientHttpRequest;
import io.micronaut.http.cookie.Cookie;
import io.micronaut.runtime.server.EmbeddedServer;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A retried exchange of the JDK client, with the Netty client on the classpath too: the request of
 * every attempt keeps the cookies of the caller and the one a filter adds, and the first attempt
 * fails with a 503 so that the second is sent from the copy.
 */
class JdkRetryCookieTest {

    static final Map<String, List<String>> COOKIES = new ConcurrentHashMap<>();
    static final Map<String, Integer> CALLS = new ConcurrentHashMap<>();

    @Test
    void aRetriedJdkExchangeKeepsTheCookiesOfTheCallerAndOfAFilterOnEveryAttempt() {
        String id = UUID.randomUUID().toString();
        try (EmbeddedServer server = ApplicationContext.run(EmbeddedServer.class, Map.of("spec.name", "JdkRetryCookieTest"));
             ApplicationContext clients = ApplicationContext.run(Map.of(
                 "spec.name", "JdkRetryCookieTest",
                 "micronaut.retry.policies.fast.delay", "10ms",
                 "micronaut.retry.policies.fast.attempts", 5,
                 "micronaut.http.services.retrying.url", server.getURL().toString(),
                 "micronaut.http.services.retrying.retry.enabled", true,
                 "micronaut.http.services.retrying.retry.policy", "fast",
                 "micronaut.http.services.retrying.retry.max-attempts", 2))) {
            DefaultJdkHttpClient client = clients.getBean(DefaultJdkHttpClientRegistry.class)
                .getClient(HttpVersionSelection.forLegacyVersion(HttpVersion.HTTP_1_1), "retrying", null);

            // with the Netty client on the classpath, the request the caller builds is a Netty request
            MutableHttpRequest<?> request = HttpRequest.GET("/jdk-retry/cookies/" + id)
                .header(HttpHeaders.COOKIE, "id=first");
            assertInstanceOf(NettyClientHttpRequest.class, request);

            String body = client.toBlocking().retrieve(request);

            // the caller's cookie and the one of the filter are sent on the first attempt and on the retried one
            assertTrue(body.contains("id=first") && body.contains("filter=2"), body);
            assertEquals(2, COOKIES.get(id).size());
            assertTrue(COOKIES.get(id).stream().allMatch(c -> c.contains("id=first") && c.contains("filter=2")));
            assertEquals(2, CALLS.get(id));
        }
    }

    @Requires(property = "spec.name", value = "JdkRetryCookieTest")
    @Controller("/jdk-retry")
    static class RetryController {
        @Get(value = "/cookies/{id}", produces = MediaType.TEXT_PLAIN)
        HttpResponse<String> cookies(String id, HttpRequest<?> request) {
            int call = CALLS.merge(id, 1, Integer::sum);
            String cookies = String.join("; ", request.getHeaders().getAll(HttpHeaders.COOKIE));
            COOKIES.computeIfAbsent(id, k -> new CopyOnWriteArrayList<>()).add(cookies);
            return call == 1
                ? HttpResponse.status(HttpStatus.SERVICE_UNAVAILABLE).body("down")
                : HttpResponse.ok(cookies);
        }
    }

    @Requires(property = "spec.name", value = "JdkRetryCookieTest")
    @ClientFilter("/jdk-retry/**")
    static class CookieFilter {
        @RequestFilter
        void cookie(MutableHttpRequest<?> request) {
            request.cookie(Cookie.of("filter", "2"));
        }
    }
}
