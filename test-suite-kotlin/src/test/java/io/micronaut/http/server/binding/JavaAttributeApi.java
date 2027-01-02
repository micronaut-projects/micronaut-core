package io.micronaut.http.server.binding;

import io.micronaut.http.annotation.Get;
import io.micronaut.http.annotation.Post;
import io.micronaut.http.annotation.QueryValue;
import io.micronaut.http.annotation.RequestAttribute;

/**
 * Endpoints declared in Java and implemented by a Kotlin controller.
 */
public interface JavaAttributeApi {

    @Get(uri = "/java-api/query", produces = "text/plain")
    String query(@QueryValue("query") String value);

    @Post(uri = "/java-api/attribute", produces = "text/plain")
    String attribute(@QueryValue("query") String value, @RequestAttribute("a-request-attribute") String attribute);
}
