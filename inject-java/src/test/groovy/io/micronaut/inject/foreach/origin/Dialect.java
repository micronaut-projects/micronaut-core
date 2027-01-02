package io.micronaut.inject.foreach.origin;

import io.micronaut.context.annotation.Primary;
import jakarta.inject.Singleton;

/**
 * A primary bean that is not derived from a database.
 */
@Singleton
@Primary
public class Dialect {
}
