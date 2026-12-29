/*
 * Copyright 2017-2026 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.scheduling

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Property
import io.micronaut.context.annotation.Prototype
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.ExpressionEvaluationException
import io.micronaut.scheduling.annotation.Scheduled
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.Issue
import spock.lang.Specification
import spock.util.concurrent.PollingConditions

import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Delayed
import java.util.concurrent.ExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@Issue('https://github.com/micronaut-projects/micronaut-core/issues/10529')
class ScheduledThisExpressionSpec extends Specification {

    void 'each bean inheriting a scheduled method runs it on its own schedule, read through this'() {
        given:
        ApplicationContext context = ApplicationContext.run(
            'spec.name': 'ScheduledThisExpressionSpec.inherited',
            'jobs.first': '0 0 1 * * *',
            'jobs.second': '0 0 2 * * *')
        Map<String, Runnable> crons = context.getBean(CronScheduler).crons

        expect:
        crons.keySet() == ['0 0 1 * * *', '0 0 2 * * *'] as Set

        when: 'the timer of the second one fires'
        crons['0 0 2 * * *'].run()

        then:
        context.getBean(FirstJob).runs.get() == 0
        context.getBean(SecondJob).runs.get() == 1

        and: 'the schedule was read once, so that the timer and what a reload compares against cannot differ'
        context.getBean(FirstJob).reads.get() == 1
        context.getBean(SecondJob).reads.get() == 1

        cleanup:
        context.close()
    }

    void 'the other members of a schedule can refer to this'() {
        given:
        ApplicationContext context = ApplicationContext.run('spec.name': 'ScheduledThisExpressionSpec.members')
        MembersJob job = context.getBean(MembersJob)

        expect:
        new PollingConditions(timeout: 10).eventually {
            job.delayed.get() > 1
            job.rated.get() > 1
            job.once.get() == 1
        }
        job.conditional.get() == 0

        cleanup:
        context.close()
    }

    void 'only a schedule that refers to this creates the bean when the method is scheduled'() {
        given:
        LazyJob.created.set(0)
        PrototypeJob.created.set(0)

        when:
        ApplicationContext context = ApplicationContext.run('spec.name': 'ScheduledThisExpressionSpec.creation')

        then: 'one instance is enough for all the members of the schedules of a method'
        LazyJob.created.get() == 0
        PrototypeJob.created.get() == 1

        cleanup:
        context.close()
    }

    void 'a bean that cannot be created to read its schedule fails the startup'() {
        when:
        ApplicationContext.run('spec.name': 'ScheduledThisExpressionSpec.failing')

        then:
        def e = thrown(ExpressionEvaluationException)
        e.message.contains('#{this.cron}')
        e.message.contains('no schedule today')
    }

    static abstract class AbstractJob {
        final AtomicInteger runs = new AtomicInteger()
        final AtomicInteger reads = new AtomicInteger()

        abstract String getCron()

        @Scheduled(cron = '#{this.cron}', scheduler = 'cron-recording')
        void run() {
            runs.incrementAndGet()
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.inherited')
    static class FirstJob extends AbstractJob {
        private final String configured

        FirstJob(@Property(name = 'jobs.first') String configured) {
            this.configured = configured
        }

        @Override
        String getCron() {
            reads.incrementAndGet()
            configured
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.inherited')
    static class SecondJob extends AbstractJob {
        private final String configured

        SecondJob(@Property(name = 'jobs.second') String configured) {
            this.configured = configured
        }

        @Override
        String getCron() {
            reads.incrementAndGet()
            configured
        }
    }

    /**
     * Records the cron tasks, which never fire by themselves.
     */
    @Singleton
    @Named('cron-recording')
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.inherited')
    static class CronScheduler extends ScheduledExecutorTaskScheduler {
        final Map<String, Runnable> crons = new ConcurrentHashMap<>()

        CronScheduler(@Named(TaskExecutors.SCHEDULED) ExecutorService executor) {
            super(executor)
        }

        @Override
        ScheduledFuture<?> schedule(String cron, String timezone, Runnable command) {
            crons.put(cron, command)
            new CompletedScheduledFuture()
        }
    }

    static class CompletedScheduledFuture extends CompletableFuture<Object> implements ScheduledFuture<Object> {
        @Override
        long getDelay(TimeUnit unit) {
            0
        }

        @Override
        int compareTo(Delayed other) {
            0
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.members')
    static class MembersJob {
        final AtomicInteger delayed = new AtomicInteger()
        final AtomicInteger rated = new AtomicInteger()
        final AtomicInteger once = new AtomicInteger()
        final AtomicInteger conditional = new AtomicInteger()

        String getInterval() {
            '20ms'
        }

        boolean isEnabled() {
            false
        }

        @Scheduled(fixedDelay = '#{this.interval}')
        void delayed() {
            delayed.incrementAndGet()
        }

        @Scheduled(fixedRate = '#{this.interval}')
        void rated() {
            rated.incrementAndGet()
        }

        @Scheduled(initialDelay = '#{this.interval}')
        void once() {
            once.incrementAndGet()
        }

        @Scheduled(fixedRate = '#{this.interval}', condition = '#{this.enabled}')
        void conditional() {
            conditional.incrementAndGet()
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.creation')
    static class LazyJob {
        static final AtomicInteger created = new AtomicInteger()

        LazyJob() {
            created.incrementAndGet()
        }

        boolean isEnabled() {
            true
        }

        @Scheduled(fixedRate = "#{'1h'}", initialDelay = '1h', condition = '#{this.enabled}')
        void run() {
        }
    }

    @Prototype
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.creation')
    static class PrototypeJob {
        static final AtomicInteger created = new AtomicInteger()

        PrototypeJob() {
            created.incrementAndGet()
        }

        String getInterval() {
            '1h'
        }

        @Scheduled(fixedRate = '#{this.interval}', initialDelay = '#{this.interval}')
        @Scheduled(fixedDelay = '#{this.interval}', initialDelay = '#{this.interval}')
        void run() {
        }
    }

    @Singleton
    @Requires(property = 'spec.name', value = 'ScheduledThisExpressionSpec.failing')
    static class FailingJob {

        FailingJob() {
            throw new IllegalStateException('no schedule today')
        }

        String getCron() {
            '* * * * * *'
        }

        @Scheduled(cron = '#{this.cron}')
        void run() {
        }
    }
}
