package io.micronaut.management.endpoint.threads.impl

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
class SerializableThreadInfoSpec extends Specification {

    void "test the copies use the property names of the JDK types"() {
        expect:
        components(SerializableThreadInfo) == beanProperties(ThreadInfo)
        components(SerializableThreadInfo.Lock) == beanProperties(LockInfo)
        components(SerializableThreadInfo.Monitor) == beanProperties(MonitorInfo)
        components(SerializableThreadInfo.StackFrame) == beanProperties(StackTraceElement)
    }

    void "test every thread and its stack frames are copied"() {
        given:
        ThreadInfo[] threads = ManagementFactory.threadMXBean.dumpAllThreads(true, true)

        when:
        List<SerializableThreadInfo> copies = threads.collect { SerializableThreadInfo.of(it) }

        then:
        copies*.threadId == threads*.threadId
        copies*.threadName == threads*.threadName
        copies.any { !it.stackTrace().isEmpty() }
        copies.collectMany { it.stackTrace() }.every { it.className() && it.methodName() }
    }

    void "test the locks a thread holds and waits on are copied"() {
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
        SerializableThreadInfo ownerData = copy(owner)
        SerializableThreadInfo blockedData = copy(blocked)
        SerializableThreadInfo.Monitor ownedMonitor = ownerData.lockedMonitors().find { it.className() == Object.name }

        then: "the blocked thread reports the monitor it waits on, and who owns it"
        blockedData.threadState() == Thread.State.BLOCKED
        blockedData.lockInfo().className() == Object.name
        blockedData.lockName() == Object.name + "@" + Integer.toHexString(blockedData.lockInfo().identityHashCode())
        blockedData.lockOwnerId() == owner.threadId()
        blockedData.lockOwnerName() == "owner-thread"

        and: "the owner reports that monitor, with the frame that took it, and the synchronizer it holds"
        ownedMonitor != null
        ownedMonitor.lockedStackDepth() >= 0
        ownedMonitor.lockedStackFrame().className() instanceof String
        ownerData.lockedSynchronizers().any { it.className().startsWith(ReentrantLock.name) }

        cleanup:
        release.countDown()
        owner?.join(30_000)
        blocked?.join(30_000)
    }

    private static SerializableThreadInfo copy(Thread thread) {
        ThreadInfo[] info = ManagementFactory.threadMXBean.getThreadInfo([thread.threadId()] as long[], true, true)
        assert info[0] != null, "$thread.name is no longer alive"
        SerializableThreadInfo.of(info[0])
    }

    private static Set<String> components(Class<?> record) {
        record.recordComponents*.name as Set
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
}
