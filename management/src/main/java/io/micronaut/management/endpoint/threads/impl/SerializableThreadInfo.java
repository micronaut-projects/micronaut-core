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
package io.micronaut.management.endpoint.threads.impl;

import io.micronaut.core.annotation.Internal;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.annotation.Nullable;

import java.lang.management.LockInfo;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.List;

/**
 * A copy of a {@link ThreadInfo} that the thread dump endpoint writes in its place.
 *
 * <p>Writing {@link ThreadInfo} itself makes the serializer introspect {@link StackTraceElement},
 * which needs {@code --add-opens java.base/java.lang} on Java 17 and later (issue 9573). These
 * records hold the same values under the same property names, so the response keeps its shape
 * and the configured naming strategy still applies to every property.</p>
 *
 * @param threadId            See {@link ThreadInfo#getThreadId()}
 * @param threadName          See {@link ThreadInfo#getThreadName()}
 * @param threadState         See {@link ThreadInfo#getThreadState()}
 * @param priority            See {@link ThreadInfo#getPriority()}
 * @param daemon              See {@link ThreadInfo#isDaemon()}
 * @param suspended           See {@link ThreadInfo#isSuspended()}
 * @param inNative            See {@link ThreadInfo#isInNative()}
 * @param blockedCount        See {@link ThreadInfo#getBlockedCount()}
 * @param blockedTime         See {@link ThreadInfo#getBlockedTime()}
 * @param waitedCount         See {@link ThreadInfo#getWaitedCount()}
 * @param waitedTime          See {@link ThreadInfo#getWaitedTime()}
 * @param lockName            See {@link ThreadInfo#getLockName()}
 * @param lockOwnerId         See {@link ThreadInfo#getLockOwnerId()}
 * @param lockOwnerName       See {@link ThreadInfo#getLockOwnerName()}
 * @param lockInfo            See {@link ThreadInfo#getLockInfo()}
 * @param lockedMonitors      See {@link ThreadInfo#getLockedMonitors()}
 * @param lockedSynchronizers See {@link ThreadInfo#getLockedSynchronizers()}
 * @param stackTrace          See {@link ThreadInfo#getStackTrace()}
 * @since 5.3.1
 */
@Internal
@Introspected
public record SerializableThreadInfo(
    long threadId,
    String threadName,
    Thread.State threadState,
    int priority,
    boolean daemon,
    boolean suspended,
    boolean inNative,
    long blockedCount,
    long blockedTime,
    long waitedCount,
    long waitedTime,
    @Nullable String lockName,
    long lockOwnerId,
    @Nullable String lockOwnerName,
    @Nullable Lock lockInfo,
    List<Monitor> lockedMonitors,
    List<Lock> lockedSynchronizers,
    List<StackFrame> stackTrace) {

    /**
     * @param threadInfo The thread info
     * @return A copy of it
     */
    public static SerializableThreadInfo of(ThreadInfo threadInfo) {
        LockInfo lock = threadInfo.getLockInfo();
        return new SerializableThreadInfo(
            threadInfo.getThreadId(),
            threadInfo.getThreadName(),
            threadInfo.getThreadState(),
            threadInfo.getPriority(),
            threadInfo.isDaemon(),
            threadInfo.isSuspended(),
            threadInfo.isInNative(),
            threadInfo.getBlockedCount(),
            threadInfo.getBlockedTime(),
            threadInfo.getWaitedCount(),
            threadInfo.getWaitedTime(),
            threadInfo.getLockName(),
            threadInfo.getLockOwnerId(),
            threadInfo.getLockOwnerName(),
            lock == null ? null : Lock.of(lock),
            Arrays.stream(threadInfo.getLockedMonitors()).map(Monitor::of).toList(),
            Arrays.stream(threadInfo.getLockedSynchronizers()).map(Lock::of).toList(),
            Arrays.stream(threadInfo.getStackTrace()).map(StackFrame::of).toList());
    }

    /**
     * A copy of a {@link LockInfo}.
     *
     * @param className        See {@link LockInfo#getClassName()}
     * @param identityHashCode See {@link LockInfo#getIdentityHashCode()}
     */
    @Introspected
    public record Lock(String className, int identityHashCode) {

        static Lock of(LockInfo lockInfo) {
            return new Lock(lockInfo.getClassName(), lockInfo.getIdentityHashCode());
        }
    }

    /**
     * A copy of a {@link MonitorInfo}.
     *
     * @param className        See {@link MonitorInfo#getClassName()}
     * @param identityHashCode See {@link MonitorInfo#getIdentityHashCode()}
     * @param lockedStackDepth See {@link MonitorInfo#getLockedStackDepth()}
     * @param lockedStackFrame See {@link MonitorInfo#getLockedStackFrame()}
     */
    @Introspected
    public record Monitor(String className, int identityHashCode, int lockedStackDepth,
                          @Nullable StackFrame lockedStackFrame) {

        static Monitor of(MonitorInfo monitorInfo) {
            StackTraceElement frame = monitorInfo.getLockedStackFrame();
            return new Monitor(monitorInfo.getClassName(), monitorInfo.getIdentityHashCode(),
                monitorInfo.getLockedStackDepth(), frame == null ? null : StackFrame.of(frame));
        }
    }

    /**
     * A copy of a {@link StackTraceElement}.
     *
     * @param classLoaderName See {@link StackTraceElement#getClassLoaderName()}
     * @param moduleName      See {@link StackTraceElement#getModuleName()}
     * @param moduleVersion   See {@link StackTraceElement#getModuleVersion()}
     * @param className       See {@link StackTraceElement#getClassName()}
     * @param methodName      See {@link StackTraceElement#getMethodName()}
     * @param fileName        See {@link StackTraceElement#getFileName()}
     * @param lineNumber      See {@link StackTraceElement#getLineNumber()}
     * @param nativeMethod    See {@link StackTraceElement#isNativeMethod()}
     */
    @Introspected
    public record StackFrame(@Nullable String classLoaderName, @Nullable String moduleName,
                             @Nullable String moduleVersion, String className, String methodName,
                             @Nullable String fileName, int lineNumber, boolean nativeMethod) {

        static StackFrame of(StackTraceElement frame) {
            return new StackFrame(frame.getClassLoaderName(), frame.getModuleName(),
                frame.getModuleVersion(), frame.getClassName(), frame.getMethodName(),
                frame.getFileName(), frame.getLineNumber(), frame.isNativeMethod());
        }
    }
}
