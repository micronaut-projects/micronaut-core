package io.micronaut.context

import io.micronaut.context.annotation.BootstrapContextCompatible
import io.micronaut.context.annotation.Requires
import io.micronaut.context.env.BootstrapPropertySourceLocator
import io.micronaut.context.env.Environment
import io.micronaut.context.env.PropertySource
import jakarta.inject.Singleton
import spock.lang.Specification

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class BootstrapLoadRefreshDeadlockSpec extends Specification {
    static CountDownLatch entered
    static CountDownLatch release
    static String action

    void "a bootstrap load that does #act while another thread refreshes ends"() {
        given:
        entered = new CountDownLatch(1)
        release = new CountDownLatch(1)
        action = act
        ApplicationContext ctx = ApplicationContext.builder()
                .properties(['spec.name': 'BootstrapLoadRefreshDeadlockSpec'])
                .bootstrapEnvironment(true).build()
        List<Throwable> failures = Collections.synchronizedList([])
        Thread starter = new Thread({ recordFailure(failures) { ctx.start() } }, 'S')
        starter.daemon = true
        starter.start()
        assert entered.await(20, TimeUnit.SECONDS)
        Thread refresher = new Thread({ recordFailure(failures) { ctx.environment.refresh() } }, 'R')
        refresher.daemon = true
        refresher.start()
        refresher.join(1000)

        when:
        release.countDown()
        starter.join(8000)
        refresher.join(8000)
        if (!failures.empty) {
            throw failures.first()
        }

        then:
        !starter.alive
        !refresher.alive
        ctx.running

        cleanup:
        release.countDown()
        if (!starter.alive && !refresher.alive) {
            // closing would wait for a start that hangs
            ctx.close()
        }

        where:
        act << ['nothing', 'add', 'refresh']
    }

    private static void recordFailure(List<Throwable> failures, Closure<?> work) {
        try {
            work()
        } catch (Throwable t) {
            failures.add(t)
        }
    }

    @BootstrapContextCompatible
    @Singleton
    @Requires(property = "spec.name", value = "BootstrapLoadRefreshDeadlockSpec")
    static class Boot implements BootstrapPropertySourceLocator {
        final BootstrapContextAccess access

        Boot(BootstrapContextAccess access) { this.access = access }

        @Override
        Iterable<PropertySource> findPropertySources(Environment environment) {
            if (Thread.currentThread().name == 'S') {
                entered.countDown()
                assert release.await(10, TimeUnit.SECONDS)
                Environment env = ((ApplicationContext) access.mainRegistry).environment
                if (action == 'add') {
                    env.addPropertySource(PropertySource.of('x', [a: 'b']))
                }
                if (action == 'refresh') {
                    env.refresh()
                }
            }
            return []
        }
    }
}
