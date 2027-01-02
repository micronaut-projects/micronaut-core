package io.micronaut.inject.foreach.origin;

import jakarta.inject.Named;
import jakarta.inject.Singleton;

/**
 * Has the same advice but is not an each bean.
 */
@Singleton
@Named("plain")
@DbAdvice
public interface PlainSession {

    String qualifier();
}
