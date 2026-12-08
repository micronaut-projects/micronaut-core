/*
 * Copyright 2017-2020 original authors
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

import io.micronaut.management.endpoint.threads.ThreadInfoMapper;
import jakarta.inject.Singleton;
import org.reactivestreams.Publisher;
import reactor.core.publisher.Flux;

import java.lang.management.LockInfo;
import java.lang.management.MonitorInfo;
import java.lang.management.ThreadInfo;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Default implementation of {@link ThreadInfoMapper} that copies each {@link ThreadInfo}
 * into a {@link Map} of the values the thread dump exposes.
 *
 * <p>A serializer that introspects these JDK types has to call {@code setAccessible} on
 * non-public members, which {@code java.base} refuses for {@code java.lang} and
 * {@code java.lang.management} unless the application passes {@code --add-opens}. That is
 * the failure reported in issue 9573. Copying the values out leaves nothing to introspect,
 * so the dump is also written by a reflection-free serializer and in a native image, where
 * no reflection metadata is registered for these types.</p>
 *
 * <p>The keys are the property names of {@link ThreadInfo}, {@link LockInfo},
 * {@link MonitorInfo} and {@link StackTraceElement}, so the response is the same JSON bean
 * serialization produced under the default serialization settings. A value that is absent
 * is kept under its key as {@code null} rather than omitted, so that the key set does not
 * depend on the thread, and the serializer's inclusion policy decides what is written.</p>
 *
 * @author James Kleeh
 * @since 1.2.0
 */
@Singleton
public class DefaultThreadInfoMapper implements ThreadInfoMapper<Map<String, Object>> {

    @Override
    public Publisher<Map<String, Object>> mapThreadInfo(Publisher<ThreadInfo> threads) {
        return Flux.from(threads).map(DefaultThreadInfoMapper::threadInfo);
    }

    private static Map<String, Object> threadInfo(ThreadInfo threadInfo) {
        LockInfo lock = threadInfo.getLockInfo();
        Map<String, Object> data = LinkedHashMap.newLinkedHashMap(18);
        data.put("threadId", threadInfo.getThreadId());
        data.put("threadName", threadInfo.getThreadName());
        data.put("threadState", threadInfo.getThreadState().name());
        data.put("priority", threadInfo.getPriority());
        data.put("daemon", threadInfo.isDaemon());
        data.put("suspended", threadInfo.isSuspended());
        data.put("inNative", threadInfo.isInNative());
        data.put("blockedCount", threadInfo.getBlockedCount());
        data.put("blockedTime", threadInfo.getBlockedTime());
        data.put("waitedCount", threadInfo.getWaitedCount());
        data.put("waitedTime", threadInfo.getWaitedTime());
        data.put("lockName", threadInfo.getLockName());
        data.put("lockOwnerId", threadInfo.getLockOwnerId());
        data.put("lockOwnerName", threadInfo.getLockOwnerName());
        data.put("lockInfo", lock == null ? null : lockInfo(lock));
        data.put("lockedMonitors", Arrays.stream(threadInfo.getLockedMonitors())
            .map(DefaultThreadInfoMapper::monitorInfo).toList());
        data.put("lockedSynchronizers", Arrays.stream(threadInfo.getLockedSynchronizers())
            .map(DefaultThreadInfoMapper::lockInfo).toList());
        data.put("stackTrace", Arrays.stream(threadInfo.getStackTrace())
            .map(DefaultThreadInfoMapper::stackFrame).toList());
        return data;
    }

    /**
     * @param lockInfo The lock
     * @return A new mutable map, which {@link #monitorInfo} adds the monitor's own values to
     */
    private static Map<String, Object> lockInfo(LockInfo lockInfo) {
        Map<String, Object> data = LinkedHashMap.newLinkedHashMap(4);
        data.put("className", lockInfo.getClassName());
        data.put("identityHashCode", lockInfo.getIdentityHashCode());
        return data;
    }

    private static Map<String, Object> monitorInfo(MonitorInfo monitorInfo) {
        StackTraceElement frame = monitorInfo.getLockedStackFrame();
        Map<String, Object> data = lockInfo(monitorInfo);
        data.put("lockedStackDepth", monitorInfo.getLockedStackDepth());
        data.put("lockedStackFrame", frame == null ? null : stackFrame(frame));
        return data;
    }

    private static Map<String, Object> stackFrame(StackTraceElement frame) {
        Map<String, Object> data = LinkedHashMap.newLinkedHashMap(8);
        data.put("classLoaderName", frame.getClassLoaderName());
        data.put("moduleName", frame.getModuleName());
        data.put("moduleVersion", frame.getModuleVersion());
        data.put("className", frame.getClassName());
        data.put("methodName", frame.getMethodName());
        data.put("fileName", frame.getFileName());
        data.put("lineNumber", frame.getLineNumber());
        data.put("nativeMethod", frame.isNativeMethod());
        return data;
    }
}
