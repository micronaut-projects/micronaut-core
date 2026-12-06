package example.micronaut;

import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.BeanCreatedEvent;
import io.micronaut.context.event.BeanCreatedEventListener;
import jakarta.inject.Singleton;

import javax.cache.CacheManager;

/**
 * A listener of an optional dependency, the JCache API, that is only on the compile classpath: the static initializer
 * of its bean definition fails at runtime, and the definition keeps the failure, which must not stop the native image
 * from being built when the definition is initialized at build time.
 */
@Singleton
@Requires(beans = CacheManager.class)
class CacheManagerListener implements BeanCreatedEventListener<CacheManager> {

    @Override
    public CacheManager onCreated(BeanCreatedEvent<CacheManager> event) {
        return event.getBean();
    }
}
