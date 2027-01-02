package io.micronaut.inject.context.retain.observed;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.inject.Singleton;

/**
 * Replaces the clients with another instance, as a listener that wraps what it receives does.
 */
@Singleton
@Requires(property = "spec.name", value = "ObservedConfigurationSpec")
@Requires(property = "observed.wrap-clients", value = "true")
public class ClientWrapper implements BeanCreatedEventListener<Client> {

    @Override
    public Client onCreated(BeanCreatedEvent<Client> event) {
        Client client = event.getBean();
        return new Client("wrapped " + client.name, client.value);
    }
}
