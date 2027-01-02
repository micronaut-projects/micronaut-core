package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.Requires;
import jakarta.inject.Inject;

/**
 * Configuration that received other configuration, under another prefix.
 */
@ConfigurationProperties("observed.relay")
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
public class RelaySettings {
    private int timeout;

    public int timeout() {
        return timeout;
    }

    @Inject
    void client(ClientSettings client) {
        this.timeout = client.getTimeout();
    }
}
