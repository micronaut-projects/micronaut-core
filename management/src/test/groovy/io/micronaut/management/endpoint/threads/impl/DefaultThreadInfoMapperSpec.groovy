package io.micronaut.management.endpoint.threads.impl

import reactor.core.publisher.Flux
import spock.lang.Issue
import spock.lang.Specification

import java.lang.management.LockInfo
import java.lang.management.ManagementFactory
import java.lang.management.MonitorInfo
import java.lang.management.ThreadInfo
import java.lang.reflect.Modifier
import java.util.concurrent.CountDownLatch
import java.util.concurrent.locks.ReentrantLock

import static java.util.concurrent.TimeUnit.SECONDS
import static org.awaitility.Awaitility.await

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/9573")
class DefaultThreadInfoMapperSpec extends Specification {

    void "test thread info is mapped to values any serializer can write"() {
        given:
        def threads = ManagementFactory.threadMXBean.dumpAllThreads(true, true)

        when:
        List<Map<String, Object>> dump = map(threads)

        then: "every thread is mapped, under the names java.lang.management.ThreadInfo itself exposes"
        dump.size() == threads.length
        dump.collect { it.keySet() }.toSet() == [beanProperties(ThreadInfo)] as Set
        dump.every { it.threadId instanceof Long && it.threadName instanceof String }

        and: "stack frames are mapped as well"
        dump.any { !it.stackTrace.isEmpty() }
        dump.collectMany { it.stackTrace }*.keySet().toSet() == [beanProperties(StackTraceElement)] as Set

        and: "nothing is left for a serializer to introspect, which java.base does not allow for its own types"
        nonPlainTypes(dump).isEmpty()
    }

    void "test the locks a thread holds and waits on are mapped"() {
        given: "a thread holding a monitor and a lock, and another blocked on that monitor"
        def monitor = new Object()
        def lock = new ReentrantLock()
        def entered = new CountDownLatch(1)
        def release = new CountDownLatch(1)
        Thread owner = Thread.start("owner-thread") {
            lock.lock()
            try {
                synchronized (monitor) {
                    entered.countDown()
                    release.await(30, SECONDS)
                }
            } finally {
                lock.unlock()
            }
        }
        entered.await(30, SECONDS)
        Thread blocked = Thread.start("blocked-thread") {
            synchronized (monitor) {
                assert true // contend on the monitor the owner holds
            }
        }
        await().atMost(30, SECONDS).until { blocked.state == Thread.State.BLOCKED }

        when:
        Map<String, Object> ownerData = mapThread(owner)
        Map<String, Object> blockedData = mapThread(blocked)
        Map<String, Object> ownedMonitor = ownerData.lockedMonitors.find { it.className == Object.name }

        then: "the blocked thread reports the monitor it waits on, and who owns it"
        blockedData.threadState == "BLOCKED"
        blockedData.lockName == Object.name + "@" + Integer.toHexString(blockedData.lockInfo.identityHashCode)
        blockedData.lockInfo.keySet() == beanProperties(LockInfo)
        blockedData.lockInfo.className == Object.name
        blockedData.lockOwnerId == owner.threadId()
        blockedData.lockOwnerName == "owner-thread"

        and: "the owner reports that monitor, with the frame that took it, and the synchronizer it holds"
        ownedMonitor != null
        ownedMonitor.keySet() == beanProperties(MonitorInfo)
        ownedMonitor.lockedStackDepth >= 0
        ownedMonitor.lockedStackFrame.keySet() == beanProperties(StackTraceElement)
        ownedMonitor.lockedStackFrame.className instanceof String
        ownerData.lockedSynchronizers.any { it.className.startsWith(ReentrantLock.name) }
        ownerData.lockedSynchronizers*.keySet().toSet() == [beanProperties(LockInfo)] as Set

        and:
        nonPlainTypes([ownerData, blockedData]).isEmpty()

        cleanup:
        release.countDown()
        owner?.join(30_000)
        blocked?.join(30_000)
    }

    private static List<Map<String, Object>> map(ThreadInfo[] threads) {
        Flux.from(new DefaultThreadInfoMapper().mapThreadInfo(Flux.fromArray(threads)))
                .collectList()
                .block()
    }

    private static Map<String, Object> mapThread(Thread thread) {
        ThreadInfo[] info = ManagementFactory.threadMXBean.getThreadInfo([thread.threadId()] as long[], true, true)
        assert info[0] != null, "$thread.name is no longer alive"
        map(info).first()
    }

    /**
     * The read-only property names of a JDK type, which are the keys bean serialization produced for it.
     */
    private static Set<String> beanProperties(Class<?> type) {
        type.methods
                .findAll {
                    it.declaringClass != Object && !Modifier.isStatic(it.modifiers) &&
                            it.parameterCount == 0 && it.name ==~ /(get|is)\p{Lu}.*/
                }
                .collect { it.name.replaceFirst(/^(get|is)/, "").uncapitalize() } as Set
    }

    private static Set<Class<?>> nonPlainTypes(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) {
            return [] as Set
        }
        if (value instanceof Map) {
            return value.values().collectMany { nonPlainTypes(it) } as Set
        }
        if (value instanceof Iterable) {
            return value.collectMany { nonPlainTypes(it) } as Set
        }
        return [value.getClass()] as Set
    }
}
