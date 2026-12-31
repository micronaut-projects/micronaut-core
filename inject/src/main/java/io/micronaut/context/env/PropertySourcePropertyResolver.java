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
package io.micronaut.context.env;

import io.micronaut.core.annotation.Internal;
import org.jspecify.annotations.NullUnmarked;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ArgumentConversionContext;
import io.micronaut.core.convert.ConversionContext;
import io.micronaut.core.convert.ConversionService;
import io.micronaut.core.convert.format.MapFormat;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.naming.conventions.StringConvention;
import io.micronaut.core.optim.StaticOptimizations;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.EnvironmentProperties;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.MapPropertyResolver;
import io.micronaut.core.value.PropertyCatalog;
import io.micronaut.core.value.PropertyResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLogger;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ListIterator;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * <p>A {@link PropertyResolver} that resolves from one or many {@link PropertySource} instances.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
@NullUnmarked
@Internal
public class PropertySourcePropertyResolver implements PropertyResolver, AutoCloseable {

    public static final DefaultPropertyEntry NULL_ENTRY = new DefaultPropertyEntry(
        "NULL", null, null, null
    );
    private static final EnvironmentProperties CURRENT_ENV = StaticOptimizations.get(EnvironmentProperties.class)
            .orElseGet(EnvironmentProperties::empty);
    private static final Pattern DOT_PATTERN = Pattern.compile("\\.");

    private static final Object NO_VALUE = new Object();
    private static final PropertyCatalog[] CONVENTIONS = {PropertyCatalog.GENERATED, PropertyCatalog.RAW};
    private static final String WILD_CARD_SUFFIX = ".*";
    private final ConversionService conversionService;
    protected final PropertyPlaceholderResolver propertyPlaceholderResolver;
    private final Logger log;

    private final Object catalogLock = new Object();
    /**
     * The catalogs and the caches derived from them, as lookups see them. Replaced as a whole, so a
     * lookup that reads this field observes a state that is never partially built.
     */
    @SuppressWarnings("java:S3077") // ResolverState is only ever published fully initialized
    private volatile ResolverState state = new ResolverState();
    /**
     * The state that catalog writes go into. The same instance as {@link #state}, except while a
     * refresh builds a replacement, or {@link #addToCopy(Runnable)} writes into a copy, or a start
     * processes its property sources into a copy, see
     * {@link #processReadPropertySource(PropertySource, PropertySource.PropertyConvention)}, that is
     * not published yet. Guarded by {@link #catalogLock}.
     */
    private ResolverState writeState = state;
    /**
     * Changed by every change that can change what a lookup or a placeholder resolution
     * returns: a property source processed, the caches reset, the state reset or a refreshed state
     * or a copy written by {@link #addToCopy(Runnable)} or by a start published. See {@link #getRevision()}. It
     * is odd while a property source is being processed into the published catalogs, and lookups
     * neither read nor fill the caches then. A cached value is kept with the revision read before
     * the catalogs, and is only used while the revision is the same, so a lookup that read the
     * catalogs before a change cannot leave its value for the lookups after it.
     */
    private final AtomicLong revision = new AtomicLong();
    /**
     * The thread {@link #refresh(Runnable)} is building a replacement state on, or
     * {@link #addToCopy(Runnable)} is writing a copy on, or a start is processing a property source
     * into its copy on, or {@code null} otherwise. Written under {@link #catalogLock}, read without it
     * by every lookup.
     */
    @SuppressWarnings("java:S3077") // a thread reference, not a mutable object
    private volatile Thread refreshingThread;
    /**
     * Whether {@link #refreshingThread} is writing a copy, in {@link #addToCopy(Runnable)} or for a
     * start, rather than building a replacement in {@link #refresh(Runnable)}. Guarded by
     * {@link #catalogLock}.
     */
    private boolean adding;
    /**
     * The thread whose start processes its property sources into {@link #writeState}, a copy that is
     * not published yet, or {@code null}. Written under {@link #catalogLock}, read without it by
     * every lookup, see {@link #readState()}.
     */
    private Thread startingThread;
    /**
     * That copy as the start's last property source has left it, which the starting thread reads
     * between two of them, or {@code null}. Written under {@link #catalogLock}.
     */
    @SuppressWarnings("java:S3077") // only read while no property source is processed into it
    private volatile ResolverState startCopy;
    /**
     * The state that the lookups of the current thread are kept on while
     * {@link #onState(ResolverState, Supplier)} runs them a second time. The outermost second run
     * removes it from the thread when it ends. A thread that made a lookup while another was in a
     * second run keeps an entry without a value, as {@link ThreadLocal#get()} leaves one. The
     * holder is a JDK type, so that a thread that outlives this resolver keeps nothing of it.
     */
    @SuppressWarnings("ThreadLocalUsage") // per resolver by design
    private final ThreadLocal<Object[]> pinnedState = new ThreadLocal<>();
    /**
     * The number of threads whose lookups are kept on a state that way. It is zero unless a
     * refresh has just overtaken a lookup, which lets every other lookup skip the per-thread check.
     */
    private final AtomicInteger pinnedThreads = new AtomicInteger();
    private final EnvironmentProperties environmentProperties = EnvironmentProperties.fork(CURRENT_ENV);

    /**
     * Creates a new, initially empty, {@link PropertySourcePropertyResolver} for the given {@link ConversionService}.
     *
     * @param conversionService The {@link ConversionService}
     * @param logEnabled        flag to enable or disable logger
     */
    public PropertySourcePropertyResolver(ConversionService conversionService, boolean logEnabled) {
        this(conversionService, logEnabled, null);
    }

    /**
     * Creates a new, initially empty, {@link PropertySourcePropertyResolver} for the given {@link ConversionService}.
     *
     * @param conversionService The {@link ConversionService}
     * @param logEnabled        flag to enable or disable logger
     * @param classLoader       The class loader to use for expression resolver service loading
     */
    public PropertySourcePropertyResolver(ConversionService conversionService, boolean logEnabled, @Nullable ClassLoader classLoader) {
        this.log = logEnabled ? LoggerFactory.getLogger(getClass()) : NOPLogger.NOP_LOGGER;
        this.conversionService = conversionService;
        this.propertyPlaceholderResolver = new DefaultPropertyPlaceholderResolver(this, conversionService, classLoader);
    }

    /**
     * Creates a new, initially empty, {@link PropertySourcePropertyResolver} for the given {@link ConversionService}.
     *
     * @param conversionService The {@link ConversionService}
     */
    public PropertySourcePropertyResolver(ConversionService conversionService) {
        this(conversionService, true);
    }

    /**
     * Creates a new, initially empty, {@link PropertySourcePropertyResolver}.
     */
    public PropertySourcePropertyResolver() {
        this(ConversionService.SHARED);
    }

    /**
     * Creates a new {@link PropertySourcePropertyResolver} for the given {@link PropertySource} instances.
     *
     * @param propertySources The {@link PropertySource} instances
     */
    public PropertySourcePropertyResolver(PropertySource @Nullable ... propertySources) {
        this(ConversionService.SHARED);
        if (propertySources != null) {
            for (PropertySource propertySource : propertySources) {
                addPropertySource(propertySource);
            }
        }
    }

    void reset() {
        synchronized (catalogLock) {
            publishStartCopy();
            ResolverState empty = new ResolverState();
            writeState = empty;
            if (refreshingThread == null) {
                state = empty;
                revision.addAndGet(2);
            }
        }
    }

    /**
     * The state a lookup reads from. Outside a refresh that is the published state. On the thread
     * that is rebuilding the catalogs it is the replacement being built, so the rebuild sees the
     * properties it has contributed so far: a {@link PropertySource} whose keys depend on what the
     * resolver already holds (micronaut-test-resources contributes only the keys the environment
     * cannot resolve) must be answered from the catalog being built, not from the one the rebuild
     * is replacing. Every other thread keeps reading the published state until the rebuild is
     * published in one step, except for a thread that {@link #onState(ResolverState, Supplier)}
     * keeps on the state a lookup has started with. The starting thread also reads its start's copy
     * between two of its property sources, such as in {@link PropertySource#getConvention()}.
     *
     * @return The state to read the catalogs and the caches from
     */
    private ResolverState readState() {
        Thread rt = refreshingThread;
        Thread current = null;
        if (rt != null) {
            current = Thread.currentThread();
            if (rt == current) {
                // Only the refreshing thread takes this branch, and it holds `catalogLock` for the
                // whole rebuild, so it reads a field that no other thread can be writing.
                return writeState;
            }
        }
        // A plain read: only a thread that has counted itself in has to see the count, and a thread
        // sees what it has written. A stale count on any other thread only decides whether it makes
        // the per-thread check, which finds nothing there.
        if (pinnedThreads.getPlain() != 0) {
            Object[] pinned = pinnedState.get();
            if (pinned != null && pinned[0] != null) {
                return (ResolverState) pinned[0];
            }
        }
        // A plain read, a hint: a stale value only leads to the checks below. A start notes its thread
        // before it keeps its copy in the volatile field, so the second check rules out another's.
        Thread st = startingThread;
        if (st != null) {
            if (current == null) {
                current = Thread.currentThread();
            }
            if (st == current) {
                ResolverState copy = startCopy;
                if (copy != null && startingThread == current) {
                    return copy;
                }
            }
        }
        return state;
    }

    /**
     * Runs lookups that come back into this resolver and have to read the given state, the one
     * their caller has read the values from. Resolving a placeholder, for one, looks the properties
     * it names up in this resolver again. Nearly always no refresh is published while the lookups
     * run, so that state is all they have read. If one was published, they may have read what it
     * published as well, and their result, or the failure they ended in, may be that of neither
     * state: they are then run again, with the lookups of the current thread kept on the given
     * state.
     *
     * @param resolverState The state the lookups have to read
     * @param lookups       The lookups, which can be run more than once
     * @param <R>           The result type
     * @return The result of the lookups
     */
    private <R> R onState(ResolverState resolverState, Supplier<R> lookups) {
        try {
            R result = lookups.get();
            if (readState() == resolverState) {
                return result;
            }
        } catch (RuntimeException e) {
            if (readState() == resolverState) {
                throw e;
            }
        }
        Object[] pinned = pinnedState.get();
        if (pinned == null) {
            pinned = new Object[1];
            pinnedState.set(pinned);
        }
        // what a second run that encloses this one keeps the thread on, nothing otherwise
        Object enclosing = pinned[0];
        boolean counted = false;
        try {
            pinnedThreads.incrementAndGet();
            counted = true;
            pinned[0] = resolverState;
            return lookups.get();
        } finally {
            // a plain store first: nothing that can fail may leave the thread on the state
            pinned[0] = enclosing;
            if (enclosing == null) {
                // the outermost second run leaves no holder on the thread
                pinnedState.remove();
            }
            if (counted) {
                pinnedThreads.decrementAndGet();
            }
        }
    }

    /**
     * Rebuilds the catalogs. The writes performed by {@code rebuild} go into a replacement state
     * while lookups keep reading the current one, and the replacement is published in a single
     * step once {@code rebuild} completes. A concurrent lookup therefore observes the properties
     * either as they were before the rebuild or as they are after it, but never a half-built
     * catalog. If {@code rebuild} throws, the replacement is discarded and the current state stays
     * published.
     *
     * @param rebuild The rebuild to run
     */
    void refresh(Runnable rebuild) {
        synchronized (catalogLock) {
            publishStartCopy();
            if (refreshingThread != null && !adding) {
                // Already inside a refresh, its outermost call publishes.
                rebuild.run();
                return;
            }
            // A refresh that a property source runs while it is added publishes as any other refresh
            // does, and the add goes on writing into a copy of what it published. If it fails, the
            // add goes on writing into its copy.
            boolean insideAdd = adding;
            ResolverState before = writeState;
            boolean published = false;
            adding = false;
            refreshingThread = Thread.currentThread();
            try {
                rebuild.run();
                state = writeState;
                revision.addAndGet(2);
                published = true;
            } finally {
                adding = insideAdd;
                refreshingThread = insideAdd ? Thread.currentThread() : null;
                if (!published) {
                    writeState = before;
                } else if (insideAdd) {
                    writeState = copyForAdd(state);
                } else {
                    writeState = state;
                }
            }
        }
    }

    /**
     * Adds property sources to the published catalogs. The writes of {@code add} go into a copy of
     * the published state, which shares the first-letter maps the add does not write into, and the
     * copy is published in a single step once {@code add} completes, also if it fails, as the writes
     * of a failed add have always been kept. A lookup on another thread therefore never iterates a
     * first-letter map that is being written. The lists and maps that indexed keys expand into are
     * written in place, as before. Inside a refresh, the add writes into the state the refresh is
     * building, as before.
     *
     * @param add The add to run
     */
    void addToCopy(Runnable add) {
        synchronized (catalogLock) {
            publishStartCopy();
            if (refreshingThread != null) {
                // the refresh or the add that this thread runs publishes what is written
                add.run();
                return;
            }
            writeState = copyForAdd(state);
            adding = true;
            refreshingThread = Thread.currentThread();
            try {
                add.run();
            } finally {
                state = writeState;
                // processing into the copy and resetting its caches leave it unchanged, as they do while a refresh builds
                revision.addAndGet(2);
                refreshingThread = null;
                adding = false;
            }
        }
    }

    /**
     * A copy of the published state for an add to write into.
     *
     * @param published The published state
     * @return The copy
     */
    private static ResolverState copyForAdd(ResolverState published) {
        // Odd from now on, as while a property source is processed into a state: a lookup that
        // reads the published state no longer caches what it reads, nor replaces what is
        // remembered for the copy, which shares those remembered values. A loop rather than
        // getAndUpdate, whose lambda would be one more class for every start to load.
        long revision = published.revision.get();
        while (!published.revision.compareAndSet(revision, revision | 1)) {
            revision = published.revision.get();
        }
        return new ResolverState(published);
    }

    /**
     * Processes a property source that a start or a refresh reads. Within a refresh, or an add on
     * this thread, it is processed into what they write, as before. Otherwise it is one of a start's
     * property sources, which all go into one copy of the published state, as an add's do, see
     * {@link #addToCopy(Runnable)}. {@link #publishStartCopy()} publishes the copy in one step once
     * the start has processed them, also if it fails, or first when anything else writes or compares
     * the catalogs between two of them. Until then lookups on other threads see the properties from
     * before the start, never a first-letter map being written; the starting thread sees the copy.
     *
     * <p>As with an add, the copy shares with the published state the lists and maps that indexed
     * keys expand into, which are written in place, and the remembered random values, which a lookup
     * on the starting thread replaces if the text has changed. So if the published state is not
     * empty, as after a refresh of a stopped environment, a lookup on another thread can see such a
     * list change, or get a new random value each time, before the copy is published.</p>
     *
     * @param propertySource The property source
     * @param convention     The property convention
     */
    void processReadPropertySource(PropertySource propertySource, PropertySource.PropertyConvention convention) {
        synchronized (catalogLock) {
            if (refreshingThread != null) {
                // under the lock only this thread can be writing, within its own refresh or add, which publishes what is written
                processPropertySource(propertySource, convention);
                return;
            }
            Thread current = Thread.currentThread();
            if (startingThread != current) {
                // the first property source of this start, or the first after its copy was published
                publishStartCopy();
                writeState = copyForAdd(state);
                startingThread = current;
            }
            // as addToCopy does: this thread's lookups read the copy, and calls nested in the property source see an add
            adding = true;
            refreshingThread = current;
            try {
                processPropertySource(propertySource, convention);
            } finally {
                refreshingThread = null;
                adding = false;
                // what this thread reads until its next property source, see readState()
                startCopy = writeState;
            }
        }
    }

    /**
     * Publishes the copy that a start processes its property sources into, if there is one: when the
     * start has processed them, also if it fails, and first by everything else that writes or
     * compares the catalogs, which then finds them as the start has left them. Does nothing within a
     * refresh, or within a property source that this thread processes.
     */
    void publishStartCopy() {
        synchronized (catalogLock) {
            if (startingThread != null && refreshingThread == null) {
                state = writeState;
                // processing into the copy left it unchanged, as an add's does
                revision.addAndGet(2);
                startingThread = null;
                startCopy = null;
            }
        }
    }

    /**
     * Notes that a start or a refresh is about to process the property sources of the given
     * snapshot into the catalogs that writes go into now. Until it has processed them all, the
     * catalogs hold no processed snapshot.
     *
     * @param snapshot The snapshot
     */
    void startProcessing(RegistrySnapshot snapshot) {
        synchronized (catalogLock) {
            publishStartCopy();
            writeState.pendingSnapshot = snapshot;
            writeState.processedSnapshot = null;
        }
    }

    /**
     * Keeps the given snapshot with the catalogs once all of its property sources are processed,
     * if they were all processed into the catalogs that writes go into now.
     *
     * @param snapshot The snapshot
     */
    void finishProcessing(RegistrySnapshot snapshot) {
        synchronized (catalogLock) {
            if (writeState.pendingSnapshot == snapshot) {
                writeState.processedSnapshot = snapshot;
            }
        }
    }

    /**
     * Processes a property source added to a running environment, see {@link #addToCopy(Runnable)},
     * unless the catalogs that writes go into hold it already: a start or a refresh that took its
     * snapshot after the add registered the property source processed it there, in its order, and
     * the add does not process it a second time, on top of the others.
     *
     * @param propertySource          The property source
     * @param convention              The property convention
     * @param snapshotsWhenRegistered How many snapshots had been taken when the add registered it
     */
    void processAddedPropertySource(PropertySource propertySource, PropertySource.PropertyConvention convention, long snapshotsWhenRegistered) {
        synchronized (catalogLock) {
            publishStartCopy();
            RegistrySnapshot snapshot = writeState.processedSnapshot;
            if (snapshot == null || snapshot.number() <= snapshotsWhenRegistered || !snapshot.propertySources().contains(propertySource)) {
                log.debug("Processing property source: {} convention: {}", propertySource.getName(), convention);
                // into a copy of the published catalogs, which lookups on other threads keep reading until it is published
                addToCopy(() -> processPropertySource(propertySource, convention));
            } else {
                log.debug("Property source {} was already processed, in its order, by the read of snapshot {}", propertySource.getName(), snapshot.number());
            }
        }
    }

    /**
     * Runs a change of the catalogs, such as a refresh, and returns what it has changed.
     *
     * @param change The change to run
     * @return The properties that the change has changed
     */
    public Map<String, Object> diff(Runnable change) {
        // Under the lock of the catalogs, which the refresh takes itself: the difference is between
        // what was published before this change and what it has published. A property source that
        // another thread adds, or another refresh, waits until the difference has been taken. The
        // lock is taken before the change runs, as a refresh takes it before the environment locks
        // its property sources, so the two locks are always taken in the same order.
        synchronized (catalogLock) {
            publishStartCopy();
            // inside an add, with what it has written so far, as before
            Map<String, DefaultPropertyEntry>[] copiedCatalog = copyCatalog((adding ? writeState : state).catalog);
            change.run();
            return diffCatalog(copiedCatalog, (adding ? writeState : state).catalog);
        }
    }


    private Map<String, Object> diffCatalog(@Nullable Map<String, DefaultPropertyEntry>[] original, @Nullable Map<String, DefaultPropertyEntry>[] newCatalog) {
        Map<String, Object> changes = new LinkedHashMap<>();
        for (int i = 0; i < original.length; i++) {
            Map<String, DefaultPropertyEntry> map = original[i];
            Map<String, DefaultPropertyEntry> newMap = newCatalog[i];
            boolean hasNew = newMap != null;
            boolean hasOld = map != null;
            if (!hasOld && hasNew) {
                changes.putAll(newMap);
            } else {
                if (!hasNew && hasOld) {
                    changes.putAll(map);
                } else if (hasOld && hasNew) {
                    diffMap(map, newMap, changes);
                }
            }
        }
        if (!changes.isEmpty()) {
            Map<String, Object> placeholdersAltered = new LinkedHashMap<>();
            for (Map<String, DefaultPropertyEntry> map :
                newCatalog) {
                if (map != null) {
                    map.forEach((key, v) -> {
                        if (v.value() instanceof String val) {
                            for (String changed : changes.keySet()) {
                                if (val.contains(changed)) {
                                    placeholdersAltered.put(key, v.value());
                                }
                            }
                        }
                    });
                }
            }
            changes.putAll(placeholdersAltered);
        }
        return changes;
    }

    private void diffMap(
        Map<String, DefaultPropertyEntry> map,
        Map<String, DefaultPropertyEntry> newMap,
        Map<String, Object> changes) {
        Map<String, DefaultPropertyEntry> remainingMap = new LinkedHashMap<>(map);
        for (Map.Entry<String, DefaultPropertyEntry> entry : newMap.entrySet()) {
            String key = entry.getKey();
            Object newValue = entry.getValue().value();
            if (!map.containsKey(key)) {
                changes.put(key, newValue);
            } else {
                Object oldValue = map.getOrDefault(key, PropertySourcePropertyResolver.NULL_ENTRY).value();
                boolean hasNew = newValue != null;
                boolean hasOld = oldValue != null;
                if (hasNew && !hasOld) {
                    changes.put(key, null);
                } else if (hasOld && !hasNew) {
                    changes.put(key, oldValue);
                } else if (hasNew && hasOld && hasChanged(newValue, oldValue)) {
                    changes.put(key, oldValue);
                }
                remainingMap.remove(key);
            }
        }
        remainingMap.forEach((key, value) -> {
            changes.put(key, value.value());
        });
    }

    private static boolean hasChanged(Object newValue, Object oldValue) {
        return !Objects.deepEquals(newValue, oldValue);
    }

    private @Nullable Map<String, DefaultPropertyEntry>[] copyCatalog(@Nullable Map<String, DefaultPropertyEntry>[] catalog) {
        Map<String, DefaultPropertyEntry>[] newCatalog = new Map[catalog.length];
        for (int i = 0; i < catalog.length; i++) {
            Map<String, DefaultPropertyEntry> entry = catalog[i];
            if (entry != null) {
                newCatalog[i] = new LinkedHashMap<>(entry);
            }
        }
        return newCatalog;
    }

    /**
     * Add a {@link PropertySource} to this resolver.
     *
     * @param propertySource The {@link PropertySource} to add
     * @return This {@link PropertySourcePropertyResolver}
     */
    public PropertySourcePropertyResolver addPropertySource(@Nullable PropertySource propertySource) {
        if (propertySource != null) {
            processPropertySource(propertySource, propertySource.getConvention());
        }
        return this;
    }

    /**
     * Add a property source for the given map.
     *
     * @param name   The name of the property source
     * @param values The values
     * @return This environment
     */
    public PropertySourcePropertyResolver addPropertySource(String name, @Nullable Map<String, ? super Object> values) {
        if (CollectionUtils.isNotEmpty(values)) {
            return addPropertySource(PropertySource.of(name, values));
        }
        return this;
    }

    @Override
    public boolean containsProperty(@Nullable String name) {
        if (StringUtils.isEmpty(name)) {
            return false;
        }
        ResolverState currentState = readState();
        long lookupRevision = currentState.revision.get();
        Boolean result = (Boolean) cached(currentState.containsCache, name, lookupRevision);
        if (result == null) {
            for (PropertyCatalog convention : CONVENTIONS) {
                Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(currentState, name, convention);
                if (entries != null) {
                    if (entries.containsKey(name)) {
                        result = true;
                        break;
                    }
                }
            }
            if (result == null) {
                result = false;
            }
            cache(currentState.containsCache, name, result, lookupRevision);
        }
        return result;
    }

    @Override
    public boolean containsProperties(@Nullable String name) {
        if (StringUtils.isEmpty(name)) {
            return false;
        }
        ResolverState currentState = readState();
        long lookupRevision = currentState.revision.get();
        Boolean cachedResult = (Boolean) cached(currentState.containsPropertiesCache, name, lookupRevision);
        if (cachedResult != null) {
            return cachedResult;
        }
        boolean found = false;
        int nameLen = name.length();
        for (PropertyCatalog propertyCatalog : CONVENTIONS) {
            Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(currentState, name, false, propertyCatalog);
            if (entries != null) {
                if (entries.containsKey(name)) {
                    found = true;
                    break;
                }
                for (String key : entries.keySet()) {
                    if (key.length() > nameLen) {
                        char sep = key.charAt(nameLen);
                        if ((sep == '.' || sep == '[') && key.startsWith(name)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (found) {
                    break;
                }
            }
        }
        cache(currentState.containsPropertiesCache, name, found, lookupRevision);
        return found;
    }

    @Override
    public Collection<String> getPropertyEntries(String name) {
        return getPropertyEntries(name, PropertyCatalog.NORMALIZED);
    }

    @Override
    public Collection<String> getPropertyEntries(String name, PropertyCatalog propertyCatalog) {
        if (StringUtils.isEmpty(name)) {
            return Collections.emptySet();
        }
        Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(name, false, propertyCatalog);
        if (entries == null) {
            return Collections.emptySet();
        }
        return collectPropertyEntries(entries, name);
    }

    private static Collection<String> collectPropertyEntries(Map<String, DefaultPropertyEntry> entries, String name) {
        int nameLen = name.length();
        int prefixLen = nameLen + 1;
        Set<String> result = null;
        for (String k : entries.keySet()) {
            if (k.length() > prefixLen && k.charAt(nameLen) == '.' && k.startsWith(name)) {
                int i = k.indexOf('.', prefixLen);
                String s = i > -1 ? k.substring(prefixLen, i) : k.substring(prefixLen);
                if (result == null) {
                    result = new HashSet<>();
                }
                result.add(s);
            }
        }
        return result != null ? result : Collections.emptySet();
    }

    @Override
    public Set<List<String>> getPropertyPathMatches(String pathPattern) {
        if (StringUtils.isEmpty(pathPattern)) {
            return Collections.emptySet();
        }
        Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(pathPattern, false, null);
        if (entries == null) {
            return Collections.emptySet();
        }
        boolean endsWithWildCard = pathPattern.endsWith(WILD_CARD_SUFFIX);
        String resolvedPattern = pathPattern
            .replace("[*]", "\\[([\\w\\d-]+?)\\]")
            .replace(".*.", "\\.([\\w\\d-]+?)\\.");
        if (endsWithWildCard) {
            resolvedPattern = resolvedPattern.replace(WILD_CARD_SUFFIX, "\\S*");
        } else {
            resolvedPattern += "\\S*";
        }
        Pattern pattern = Pattern.compile(resolvedPattern);
        Set<List<String>> results = null;
        for (String key : entries.keySet()) {
            Matcher matcher = pattern.matcher(key);
            if (matcher.matches()) {
                int i = matcher.groupCount();
                if (i > 0) {
                    if (results == null) {
                        results = new HashSet<>();
                    }
                    if (i == 1) {
                        results.add(Collections.singletonList(matcher.group(1)));
                    } else {
                        List<String> resolved = new ArrayList<>(i);
                        for (int j = 0; j < i; j++) {
                            resolved.add(matcher.group(j + 1));
                        }
                        results.add(CollectionUtils.unmodifiableList(resolved));
                    }
                }
            }
        }
        return results != null ? Collections.unmodifiableSet(results) : Collections.emptySet();
    }

    @Override
    public Map<String, Object> getProperties(@Nullable String name, @Nullable StringConvention keyFormat) {
        if (StringUtils.isEmpty(name)) {
            return Collections.emptyMap();
        }
        // one state for the entries and for the placeholders that their values hold
        return onState(readState(), () -> resolveProperties(name, keyFormat));
    }

    private Map<String, Object> resolveProperties(String name, @Nullable StringConvention keyFormat) {
        Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(name, false, keyFormat == StringConvention.RAW ? PropertyCatalog.RAW : PropertyCatalog.GENERATED);
        if (entries != null) {
            if (keyFormat == null) {
                keyFormat = StringConvention.RAW;
            }
            return resolveSubMap(
                    name,
                    entries,
                    ConversionContext.MAP,
                    keyFormat,
                    MapFormat.MapTransformation.FLAT
            );
        } else {
            entries = resolveEntriesForKey(name, false, PropertyCatalog.GENERATED);
            if (keyFormat == null) {
                keyFormat = StringConvention.RAW;
            }
            if (entries == null) {
                return Collections.emptyMap();
            }
            return resolveSubMap(
                    name,
                    entries,
                    ConversionContext.MAP,
                    keyFormat,
                    MapFormat.MapTransformation.FLAT
            );
        }
    }

    @Override
    public <T> Optional<T> getProperty(String name, ArgumentConversionContext<T> conversionContext) {
        if (StringUtils.isEmpty(name)) {
            return Optional.empty();
        }
        Objects.requireNonNull(conversionContext, "Conversion context should not be null");
        Class<T> requiredType = conversionContext.getArgument().getType();
        boolean cacheableType = ClassUtils.isJavaLangType(requiredType);
        // A single read of the state, so the catalogs and the caches this lookup consults cannot be
        // replaced underneath it by a concurrent refresh.
        ResolverState currentState = readState();
        long lookupRevision = currentState.revision.get();
        ConversionCacheKey cacheKey = null;
        if (cacheableType && (lookupRevision & 1) == 0) {
            cacheKey = new ConversionCacheKey(name, requiredType);
            Object cached = cached(currentState.resolvedValueCache, cacheKey, lookupRevision);
            if (cached != null) {
                return cached == NO_VALUE ? Optional.empty() : Optional.of((T) cached);
            }
        }
        @Nullable Object value = cached(currentState.placeholderResolutionCache, name, lookupRevision);
        // entries map to get the value from, only populated if there's a cache miss with placeholderResolutionCache
        Map<String, DefaultPropertyEntry> entries = null;
        boolean isRaw = false;
        if (value == null) {
            entries = resolveEntriesForKey(currentState, name, PropertyCatalog.GENERATED);
            if (entries == null) {
                entries = resolveEntriesForKey(currentState, name, PropertyCatalog.RAW);
                isRaw = true;
            }
        }
        if (entries != null || value != null) {
            if (value == null) {
                value = entries.getOrDefault(name, NULL_ENTRY).value();
            }
            int bracketIdx = -2;
            if (value == null) {
                String normalized = normalizeName(name);
                if (!normalized.equals(name)) {
                    value = entries.getOrDefault(normalized, NULL_ENTRY).value();
                }
                if (value == null && !isRaw) {
                    bracketIdx = name.indexOf('[');
                    if (bracketIdx == -1) {
                        // last chance lookup the raw value
                        Map<String, DefaultPropertyEntry> rawEntries = resolveEntriesForKey(currentState, name, PropertyCatalog.RAW);
                        value = rawEntries != null ? rawEntries.getOrDefault(name, NULL_ENTRY).value() : null;
                        if (value != null) {
                            entries = rawEntries;
                        }
                    }
                }
            }
            if (value == null) {
                int i = bracketIdx == -2 ? name.indexOf('[') : bracketIdx;
                if (i > -1 && name.endsWith("]") && name.indexOf('[', i + 1) == -1) {
                    String newKey = name.substring(0, i);
                    value = entries.getOrDefault(newKey, NULL_ENTRY).value();
                    String index = name.substring(i + 1, name.length() - 1);
                    if (StringUtils.isNotEmpty(index)) {
                        if (value != null) {
                            if (value instanceof List<?> list) {
                                try {
                                    int number = Integer.parseInt(index);
                                    // an index past the end of the list, e.g. one a refresh removed, has no value
                                    value = number >= 0 && number < list.size() ? list.get(number) : null;
                                } catch (NumberFormatException e) {
                                    // ignore
                                }
                            } else if (value instanceof Map<?, ?> map) {
                                try {
                                    value = map.get(index);
                                } catch (NumberFormatException e) {
                                    // ignore
                                }
                            }
                        } else {
                            String subKey = newKey + '.' + index;
                            value = entries.getOrDefault(subKey, NULL_ENTRY).value();
                        }
                    }
                } else if (i > -1) {
                    // an index in the middle of the name, e.g. foo[0].bar or foo[0].bar[1].baz
                    value = resolveNestedIndexedValue(entries, name, i);
                }
            }

            if (value != null) {
                Optional<T> converted;
                if (entries != null) {
                    // iff entries is null, the value is from placeholderResolutionCache and doesn't need this step
                    value = resolvePlaceHoldersIfNecessary(currentState, value, name, lookupRevision);
                    cache(currentState.placeholderResolutionCache, name, value, lookupRevision);
                }
                if (value instanceof Map<?, ?> map && isMapOfSimpleValues(conversionContext.getArgument())
                    && mapTransformation(conversionContext) != MapFormat.MapTransformation.NESTED) {
                    value = flatten(currentState, name, map, keyFormat(conversionContext), lookupRevision);
                }
                if (requiredType.isInstance(value) && !CollectionUtils.isIterableOrMap(requiredType)) {
                    converted = (Optional<T>) Optional.of(value);
                } else {
                    converted = conversionService.convert(value, conversionContext);
                }

                if (log.isTraceEnabled()) {
                    if (converted.isPresent()) {
                        log.trace("Resolved value [{}] for property: {}", converted.get(), name);
                    } else {
                        log.trace("Resolved value [{}] cannot be converted to type [{}] for property: {}", value, conversionContext.getArgument(), name);
                    }
                }

                if (cacheKey != null) {
                    cache(currentState.resolvedValueCache, cacheKey, converted.orElse((T) NO_VALUE), lookupRevision);
                }
                return converted;
            } else if (cacheableType) {
                if (cacheKey != null) {
                    cache(currentState.resolvedValueCache, cacheKey, NO_VALUE, lookupRevision);
                }
                return Optional.empty();
            } else if (Properties.class.isAssignableFrom(requiredType)) {
                Properties properties = resolveSubProperties(currentState, name, entries, conversionContext);
                return Optional.of((T) properties);
            } else if (Map.class.isAssignableFrom(requiredType)) {
                Map<String, Object> subMap = resolveSubMap(currentState, name, entries, conversionContext);
                if (!subMap.isEmpty()) {
                    return conversionService.convert(subMap, Map.class, requiredType, conversionContext);
                } else {
                    return (Optional<T>) Optional.of(subMap);
                }
            } else if (PropertyResolver.class.isAssignableFrom(requiredType)) {
                Map<String, Object> subMap = resolveSubMap(currentState, name, entries, conversionContext);
                return Optional.of((T) new MapPropertyResolver(subMap, conversionService));
            } else if (isMapConvertible(requiredType)) {
                Map<String, Object> subMap = resolveSubMap(currentState, name, entries, conversionContext);
                if (subMap.isEmpty()) {
                    return Optional.empty();
                }
                return conversionService.convert(subMap, Map.class, requiredType, conversionContext);
            }
        }

        log.trace("No value found for property: {}", name);

        if (Properties.class.isAssignableFrom(requiredType)) {
            return Optional.of((T) new Properties());
        } else if (Map.class.isAssignableFrom(requiredType)) {
            return Optional.of((T) Collections.emptyMap());
        }
        return Optional.empty();
    }

    /**
     * Resolves a value for a name that contains an index which is followed by further segments,
     * for example {@code foo[0].bar} or {@code foo[0].bar[1]}, by walking the expanded container
     * stored under the un-indexed base name.
     *
     * @param entries The entries
     * @param name The property name
     * @param firstBracket The index of the first {@code [} in the name
     * @return The value or {@code null}
     */
    private static @Nullable Object resolveNestedIndexedValue(Map<String, DefaultPropertyEntry> entries, String name, int firstBracket) {
        Object current = entries.getOrDefault(name.substring(0, firstBracket), NULL_ENTRY).value();
        int pos = firstBracket;
        int length = name.length();
        while (current != null && pos < length) {
            char c = name.charAt(pos);
            if (c == '[') {
                int end = name.indexOf(']', pos);
                if (end == -1) {
                    return null;
                }
                String index = name.substring(pos + 1, end);
                if (current instanceof List<?> list) {
                    if (!StringUtils.isDigits(index)) {
                        return null;
                    }
                    int number = Integer.parseInt(index);
                    current = number < list.size() ? list.get(number) : null;
                } else if (current instanceof Map<?, ?> map) {
                    current = map.get(index);
                } else {
                    return null;
                }
                pos = end + 1;
            } else if (c == '.') {
                if (!(current instanceof Map<?, ?> map)) {
                    return null;
                }
                // the expanded container keys a map entry by everything up to the next index,
                // e.g. foo[0].bar.baz[0] is stored as {"bar.baz": [...]}, fall back to a single segment
                int nextBracket = name.indexOf('[', pos);
                int end = nextBracket == -1 ? length : nextBracket;
                Object next = map.get(name.substring(pos + 1, end));
                if (next == null) {
                    int nextDot = name.indexOf('.', pos + 1);
                    if (nextDot != -1 && nextDot < end) {
                        end = nextDot;
                        next = map.get(name.substring(pos + 1, end));
                    }
                }
                current = next;
                pos = end;
            } else {
                return null;
            }
        }
        return current;
    }

    /**
     * Whether the given type is a map-like type that sub-properties can be resolved into.
     *
     * <p>A converter is only considered when it is registered for a {@link Map} source. Converters
     * that are merely reachable through the generic {@link Object} source (for example
     * {@code Object -> List} or {@code Object -> String}) must not divert a property lookup into
     * sub-map resolution, as that would change the meaning of unrelated {@code @Value} injection
     * points.</p>
     *
     * @param requiredType The required type
     * @return True if sub-properties should be resolved and converted into the required type
     */
    private boolean isMapConvertible(Class<?> requiredType) {
        return conversionService.canConvert(Map.class, requiredType)
            && !conversionService.canConvert(Object.class, requiredType);
    }

    /**
     * Returns a combined Map of all properties in the catalog.
     *
     * @param keyConvention  The map key convention
     * @param transformation The map format
     * @return Map of all properties
     */
    public Map<String, Object> getAllProperties(StringConvention keyConvention, MapFormat.MapTransformation transformation) {
        Map<String, Object> map = new HashMap<>();
        boolean isNested = transformation == MapFormat.MapTransformation.NESTED;
        ResolverState currentState = readState();
        Arrays
            .stream(getCatalog(currentState, keyConvention == StringConvention.RAW ? PropertyCatalog.RAW : PropertyCatalog.GENERATED))
            .filter(Objects::nonNull)
            .map(Map::entrySet)
            .flatMap(Collection::stream)
            .forEach((Map.Entry<String, DefaultPropertyEntry> entry) -> {
                String k = keyConvention.format(entry.getKey());
                Object value = resolvePlaceHoldersIfNecessary(currentState, entry.getValue().value());
                Map finalMap = map;
                int index = k.indexOf('.');
                if (index != -1 && isNested) {
                    String[] keys = DOT_PATTERN.split(k);
                    for (int i = 0; i < keys.length - 1; i++) {
                        if (!finalMap.containsKey(keys[i])) {
                            finalMap.put(keys[i], new HashMap<>());
                        }
                        Object next = finalMap.get(keys[i]);
                        if (next instanceof Map theMap) {
                            finalMap = theMap;
                        }
                    }
                    finalMap.put(keys[keys.length - 1], value);
                } else {
                    finalMap.put(k, value);
                }
            });

        return map;
    }

    /**
     * @param name              The property name
     * @param entries           The entries
     * @param conversionContext The conversion context
     * @return The subproperties
     */
    protected Properties resolveSubProperties(String name, Map<String, DefaultPropertyEntry> entries, ArgumentConversionContext<?> conversionContext) {
        // special handling for maps for resolving sub keys
        Properties properties = new Properties();
        StringConvention keyConvention = keyFormat(conversionContext);
        // The state of this thread. A lookup of this class comes here through onState, which makes
        // it the state the entries were read from.
        ResolverState currentState = readState();
        if (keyConvention == StringConvention.RAW) {
            entries = resolveEntriesForKey(name, false, PropertyCatalog.RAW);
        }
        String prefix = name + '.';
        entries.entrySet().stream()
            .filter(map -> map.getKey().startsWith(prefix))
            .forEach(entry -> {
                DefaultPropertyEntry propertyEntry = entry.getValue();
                Object value = propertyEntry.value();
                if (value != null) {
                    String key = entry.getKey().substring(prefix.length());
                    key = keyConvention != null ? keyConvention.format(key) : key;
                    properties.put(key, resolvePlaceHoldersIfNecessary(currentState, value.toString()));
                }
            });

        return properties;
    }

    private Properties resolveSubProperties(ResolverState resolverState, String name, Map<String, DefaultPropertyEntry> entries, ArgumentConversionContext<?> conversionContext) {
        // through the overridable method, which reads the state of the current thread
        return onState(resolverState, () -> resolveSubProperties(name, entries, conversionContext));
    }

    /**
     * @param name              The property name
     * @param entries           The entries
     * @param conversionContext The conversion context
     * @return The submap
     */
    protected Map<String, Object> resolveSubMap(String name, Map<String, DefaultPropertyEntry> entries, ArgumentConversionContext<?> conversionContext) {
        // special handling for maps for resolving sub keys
        StringConvention keyConvention = keyFormat(conversionContext);
        if (keyConvention == StringConvention.RAW) {
            entries = resolveEntriesForKey(name, false, PropertyCatalog.RAW);
        }
        MapFormat.MapTransformation transformation = mapTransformation(conversionContext);
        if (transformation != MapFormat.MapTransformation.NESTED && isMapOfSimpleValues(conversionContext.getArgument())) {
            Argument<?> valueType = transformation == MapFormat.MapTransformation.FLAT
                ? conversionContext.getTypeVariable("V").orElse(Argument.OBJECT_ARGUMENT) : null;
            ResolverState currentState = readState();
            FlatMap flat = new FlatMap(currentState, name, keyConvention, currentState.revision.get());
            flat.addEntries(entries, Long.MIN_VALUE);
            Map<String, Object> subMap = LinkedHashMap.newLinkedHashMap(flat.values.size());
            flat.values.forEach((key, value) -> subMap.put(
                key.toString(),
                valueType != null && value != null ? conversionService.convert(value, valueType).orElse(null) : value
            ));
            // otherwise the values are converted with the map, which leaves out those that can't be
            return subMap;
        }
        if (transformation == null) {
            transformation = MapFormat.MapTransformation.NESTED;
        }
        return resolveSubMap(name, entries, conversionContext, keyConvention, transformation);
    }

    /**
     * @param conversionContext The conversion context
     * @return The key format that {@link MapFormat} declares, or {@code null} if it declares none
     */
    private static @Nullable StringConvention keyFormat(ArgumentConversionContext<?> conversionContext) {
        return conversionContext.getAnnotationMetadata()
            .enumValue(MapFormat.class, "keyFormat", StringConvention.class)
            .orElse(null);
    }

    /**
     * @param conversionContext The conversion context
     * @return The transformation that {@link MapFormat} declares, or {@code null} if it declares none
     */
    private static MapFormat.@Nullable MapTransformation mapTransformation(ArgumentConversionContext<?> conversionContext) {
        return conversionContext.getAnnotationMetadata()
            .enumValue(MapFormat.class, "transformation", MapFormat.MapTransformation.class)
            .orElse(null);
    }

    /**
     * Whether the argument is a map whose values, such as strings or numbers, can't hold a nested map.
     *
     * @param argument The argument
     * @return True if it is
     */
    private static boolean isMapOfSimpleValues(Argument<?> argument) {
        if (!Map.class.isAssignableFrom(argument.getType())) {
            return false;
        }
        Argument<?> valueArgument = argument.getTypeVariable("V").orElse(null);
        if (valueArgument == null) {
            return false;
        }
        Class<?> valueType = valueArgument.getType();
        return valueType.isEnum() || ClassUtils.isJavaBasicType(valueType);
    }

    /**
     * Flattens a map that is the value of a property, together with the properties below it that were written later.
     *
     * @param resolverState  The state the map was read from
     * @param name           The name of the property
     * @param map            The map
     * @param keyConvention  The key convention to use
     * @param lookupRevision The revision read before the catalogs
     * @return The flat map
     */
    private Map<Object, Object> flatten(ResolverState resolverState, String name, Map<?, ?> map, @Nullable StringConvention keyConvention, long lookupRevision) {
        if (keyConvention == StringConvention.RAW) {
            Map<Object, Object> flat = flatten(resolverState, PropertyCatalog.RAW, name, map, keyConvention, lookupRevision);
            if (flat != null) {
                return flat;
            }
        }
        Map<Object, Object> flat = flatten(resolverState, PropertyCatalog.GENERATED, name, map, keyConvention, lookupRevision);
        if (flat != null) {
            return flat;
        }
        // not a property of its own, such as an element of a list
        FlatMap only = new FlatMap(resolverState, name, keyConvention, lookupRevision);
        only.addMap("", map);
        return only.values;
    }

    private @Nullable Map<Object, Object> flatten(ResolverState resolverState, PropertyCatalog catalog, String name, Map<?, ?> map, @Nullable StringConvention keyConvention, long lookupRevision) {
        Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(resolverState, name, catalog);
        if (entries == null) {
            return null;
        }
        // the name the property was found under, as in a lookup of its value
        String property = entries.getOrDefault(name, NULL_ENTRY).value() != null ? name : normalizeName(name);
        DefaultPropertyEntry root = entries.getOrDefault(property, NULL_ENTRY);
        if (root.value() == null) {
            return null;
        }
        FlatMap flat = new FlatMap(resolverState, property, keyConvention, lookupRevision);
        flat.addEntries(entries, root.order());
        // the map of the catalog has the spelling of its keys, unless the value is a placeholder
        flat.addMap("", root.value() instanceof Map<?, ?> own ? own : map);
        return flat.values;
    }

    private Map<String, Object> resolveSubMap(ResolverState resolverState, String name, Map<String, DefaultPropertyEntry> entries, ArgumentConversionContext<?> conversionContext) {
        // through the overridable method, which reads the state of the current thread
        return onState(resolverState, () -> resolveSubMap(name, entries, conversionContext));
    }

    /**
     * Resolves a submap for the given name and parameters.
     *
     * @param name The name
     * @param entries The entries
     * @param conversionContext The conversion context
     * @param keyConvention The key convention to use
     * @param transformation The map transformation to apply
     * @return The resulting map
     */
    protected Map<String, Object> resolveSubMap(
            String name,
            Map<String, DefaultPropertyEntry> entries,
            ArgumentConversionContext<?> conversionContext,
            @Nullable StringConvention keyConvention,
            MapFormat.MapTransformation transformation) {
        final Argument<?> valueType = conversionContext.getTypeVariable("V").orElse(Argument.OBJECT_ARGUMENT);
        boolean valueTypeIsList = List.class.isAssignableFrom(valueType.getType());
        boolean convertValue = valueType != Argument.OBJECT_ARGUMENT;
        Map<String, Object> subMap = null;
        // The state of this thread. A lookup of this class comes here through onState, which makes
        // it the state the entries were read from.
        ResolverState currentState = readState();

        int nameLen = name.length();
        int prefixLen = nameLen + 1;
        for (Map.Entry<String, DefaultPropertyEntry> entry : entries.entrySet()) {
            final String key = entry.getKey();
            if (key.length() <= prefixLen || key.charAt(nameLen) != '.' || !key.startsWith(name)) {
                continue;
            }
            if (valueTypeIsList && key.endsWith("]") && key.indexOf('[', prefixLen) > -1) {
                continue;
            }
            if (subMap == null) {
                subMap = new LinkedHashMap<>();
            }
            String subMapKey = key.substring(prefixLen);

            Object value = resolvePlaceHoldersIfNecessary(currentState, entry.getValue().value());

            if (transformation == MapFormat.MapTransformation.FLAT) {
                subMapKey = keyConvention != null ? keyConvention.format(subMapKey) : subMapKey;
                if (convertValue && value != null) {
                    value = conversionService.convert(value, valueType).orElse(null);
                }
                subMap.put(subMapKey, value);
            } else {
                processSubmapKey(
                        subMap,
                        subMapKey,
                        value,
                        keyConvention
                );
            }
        }
        return subMap != null ? subMap : Collections.emptyMap();
    }

    /**
     * @param properties The property source
     * @param convention The property convention
     */
    @SuppressWarnings("MagicNumber")
    protected void processPropertySource(PropertySource properties, PropertySource.PropertyConvention convention) {
        synchronized (catalogLock) {
            publishStartCopy();
            // The state the writes go into: the published one, or the replacement a refresh publishes
            ResolverState target = writeState;
            // odd while its catalogs change
            target.revision.incrementAndGet();
            try {
                processProperties(properties, convention);
            } finally {
                target.revision.incrementAndGet();
                if (refreshingThread == null) {
                    // the publication of a refresh changes it otherwise
                    revision.incrementAndGet();
                }
            }
        }
    }

    private void processProperties(PropertySource properties, PropertySource.PropertyConvention convention) {
        PropertySource.Origin origin = properties.getOrigin();
        boolean isEnv = convention == PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE;
        boolean trace = log.isTraceEnabled();
        for (String property : properties) {
            if (property.isEmpty()) {
                continue;
            }
            char firstChar = property.charAt(0);
            if (firstChar < 128 && !isAsciiLetter(firstChar)) {
                continue;
            }

            if (trace) {
                log.trace("Processing property key {}", property);
            }

            Object value = properties.get(property);
            // Re-read writeState after properties.get(): a property source may re-entrantly stop or refresh the resolver.
            ResolverState target = writeState;

            if (isEnv) {
                populateRawCatalog(target, property, value, convention, origin);
                List<String> resolvedProperties = environmentProperties.findPropertyNamesForEnvironmentVariable(property);
                int count = resolvedProperties.size();
                if (count == 0) {
                    continue;
                }
                String firstResolved = resolvedProperties.get(0);
                int initialCapacity = Math.max(5, count);
                Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(target, firstResolved, true, PropertyCatalog.GENERATED, initialCapacity);
                Map<String, DefaultPropertyEntry> normalized = resolveEntriesForKey(target, firstResolved, true, PropertyCatalog.NORMALIZED, 5);
                if (entries == null && normalized == null) {
                    continue;
                }
                boolean hasBracket = property.indexOf('[') > -1;
                boolean isListOrMap = value instanceof List || value instanceof Map;
                if (!hasBracket) {
                    for (int idx = 0; idx < count; idx++) {
                        String resolvedProperty = resolvedProperties.get(idx);
                        DefaultPropertyEntry entry = new DefaultPropertyEntry(resolvedProperty, value, property, origin);
                        if (entries != null) {
                            if (isListOrMap) {
                                collapseProperty(property, resolvedProperty, entries, value, origin, entry.order());
                            }
                            entries.put(resolvedProperty, entry);
                        }
                        if (idx == 0 && normalized != null) {
                            normalized.put(resolvedProperty, entry);
                        }
                    }
                } else {
                    for (int idx = 0; idx < count; idx++) {
                        String resolvedProperty = resolvedProperties.get(idx);
                        int i = resolvedProperty.indexOf('[');
                        String propertyName = resolvedProperty.substring(0, i);
                        if (entries != null) {
                            entries.put(resolvedProperty, new DefaultPropertyEntry(resolvedProperty, value, property, origin));
                            expandIndexedProperty(entries, propertyName, resolvedProperty.substring(i), value, property, origin);
                        }
                        if (idx == 0 && normalized != null) {
                            normalized.put(propertyName, new DefaultPropertyEntry(propertyName, value, property, origin));
                        }
                    }
                }
            } else {
                populateRawCatalog(target, property, value, convention, origin);
                String resolvedProperty = NameUtils.hyphenate(property, true);
                int i = resolvedProperty.indexOf('[');
                if (i > -1) {
                    String propertyName = resolvedProperty.substring(0, i);
                    Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(target, propertyName, true, PropertyCatalog.GENERATED, 5);
                    if (entries != null) {
                        entries.put(resolvedProperty, new DefaultPropertyEntry(resolvedProperty, value, property, origin));
                        expandIndexedProperty(entries, propertyName, resolvedProperty.substring(i), value, property, origin);
                    }
                    Map<String, DefaultPropertyEntry> normalized = resolveEntriesForKey(target, resolvedProperty, true, PropertyCatalog.NORMALIZED, 5);
                    if (normalized != null) {
                        normalized.put(propertyName, new DefaultPropertyEntry(propertyName, value, property, origin));
                    }
                } else {
                    DefaultPropertyEntry entry = new DefaultPropertyEntry(resolvedProperty, value, property, origin);
                    Map<String, DefaultPropertyEntry> entries = resolveEntriesForKey(target, resolvedProperty, true, PropertyCatalog.GENERATED, 5);
                    if (entries != null) {
                        if (value instanceof List || value instanceof Map) {
                            collapseProperty(property, resolvedProperty, entries, value, origin, entry.order());
                        }
                        entries.put(resolvedProperty, entry);
                    }
                    Map<String, DefaultPropertyEntry> normalized = resolveEntriesForKey(target, resolvedProperty, true, PropertyCatalog.NORMALIZED, 5);
                    if (normalized != null) {
                        normalized.put(resolvedProperty, entry);
                    }
                }
            }
        }
        // A lookup can cache a miss between reset() and catalog reinitialization.
        // Clear those entries after the rebuilt catalog becomes visible.
        resetCaches();
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    /**
     * Populates the RAW catalog for a single property: the verbatim entry under its own key, plus,
     * for an indexed key, the expanded aggregate under the verbatim base name. Aggregating in RAW
     * as well as in GENERATED is what preserves the spelling of a map key nested under an indexed
     * segment, since GENERATED sees only the hyphenated key.
     *
     * <p>Skipped for {@link PropertySource.PropertyConvention#ENVIRONMENT_VARIABLE}, which has no
     * original spelling left to preserve: {@code EnvironmentPropertySource.getEnv} rewrites
     * {@code A_0__B} into the verbatim key {@code A[0]_B}, and expanding that verbatim would
     * misread the trailing {@code _B} as part of the map key rather than as a property
     * delimiter.</p>
     *
     * @param property The verbatim property key
     * @param value The property value
     * @param convention The property convention
     * @param origin The origin of the property source
     */
    private void populateRawCatalog(
        ResolverState target,
        String property,
        Object value,
        PropertySource.PropertyConvention convention,
        PropertySource.Origin origin) {

        int bracket = property.indexOf('[');

        Map<String, DefaultPropertyEntry> rawEntries = resolveEntriesForKey(target, property, true, PropertyCatalog.RAW, 5);
        if (rawEntries != null) {
            if (bracket < 0) {
                // Only a key without an index can be an aggregate base. The value goes in by
                // reference, so RAW no longer owns whatever it held under this name; the next
                // indexed key targeting it takes its own copy below.
                target.rawOwnedBases.remove(property);
            }
            rawEntries.put(property, new DefaultPropertyEntry(
                property,
                value,
                property,
                origin
            ));
        }

        if (bracket <= 0 || convention == PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE) {
            return;
        }
        String baseName = property.substring(0, bracket);
        Map<String, DefaultPropertyEntry> baseEntries = resolveEntriesForKey(target, baseName, true, PropertyCatalog.RAW, 5);
        if (baseEntries == null) {
            return;
        }

        // The expansion below mutates the aggregate in place, so RAW has to own it. It does not
        // yet if a bare key last stored it by reference, so take a copy on the first indexed key
        // to target this base since then. This must happen before the GENERATED expansion for the
        // same key, which mutates its own aggregate in place and may share that very instance:
        // copied afterwards, RAW would inherit GENERATED's hyphenated spelling.
        if (target.rawOwnedBases.add(baseName)) {
            DefaultPropertyEntry existing = baseEntries.get(baseName);
            if (existing != null) {
                baseEntries.put(baseName, new DefaultPropertyEntry(
                    baseName,
                    deepCopyForRawExpansion(existing.value()),
                    existing.raw(),
                    existing.origin(),
                    // a copy, not a write: what was written after the original still counts as later
                    existing.order()
                ));
            }
        }

        // expandProperty stores this value into the aggregate by reference, so a container that
        // GENERATED can reach too would be mutated by a later key drilling into the same index.
        // Scalars, which are the overwhelming majority, pass through untouched.
        expandIndexedProperty(
            baseEntries,
            baseName,
            property.substring(bracket),
            deepCopyForRawExpansion(value),
            property,
            origin
        );
    }

    /**
     * Recursively duplicates the {@link List} and {@link Map} spine of a value, so that RAW can
     * expand into its own copy without mutating the property source's value or the instance the
     * GENERATED catalog serves.
     *
     * <p>Every other value is shared rather than copied, which is safe because expansion only ever
     * mutates a {@code List} by index or a {@code Map} by key: an array, a {@code Set} or a leaf
     * is never written through. Note that a copied {@code Map} becomes a {@link LinkedHashMap}, so
     * a source supplying a sorted or case-insensitive map keeps its iteration order at the point
     * of copying but not its behaviour for keys added afterwards.</p>
     *
     * @param value The value to copy
     * @return An equivalent value whose containers are independently mutable
     */
    private static Object deepCopyForRawExpansion(Object value) {
        if (value instanceof List<?> list) {
            List<Object> copy = new ArrayList<>(list.size());
            for (Object element : list) {
                copy.add(deepCopyForRawExpansion(element));
            }
            return copy;
        }
        if (value instanceof Map<?, ?> map) {
            Map<Object, Object> copy = new LinkedHashMap<>(map.size());
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                copy.put(entry.getKey(), deepCopyForRawExpansion(entry.getValue()));
            }
            return copy;
        }
        return value;
    }

    /**
     * Expands an indexed property (e.g. {@code foo[0].bar}) into the given entries map under its
     * base name, building the container value and writing it back to {@code entries} as it grows.
     *
     * @param entries The catalog entries map to read the existing container from and write the
     *                expanded container to, keyed by {@code baseName}
     * @param baseName The un-indexed base property name (e.g. {@code foo})
     * @param indexSuffix The indexed remainder of the property, starting with {@code [} (e.g. {@code [0].bar})
     * @param value The value to place at the indexed location
     * @param originalProperty The original, unresolved property key, recorded on the entry
     * @param origin The origin of the property source, recorded on the entry
     */
    private void expandIndexedProperty(
        Map<String, DefaultPropertyEntry> entries,
        String baseName,
        String indexSuffix,
        Object value,
        String originalProperty,
        PropertySource.Origin origin) {
        expandProperty(
            indexSuffix,
            val -> entries.put(baseName, new DefaultPropertyEntry(
                baseName,
                val,
                originalProperty,
                origin
            )),
            () -> entries.getOrDefault(baseName, NULL_ENTRY).value(),
            value
        );
    }

    private void expandProperty(String property, Consumer<Object> containerSet, Supplier<Object> containerGet, Object actualValue) {
        if (StringUtils.isEmpty(property)) {
            containerSet.accept(actualValue);
            return;
        }
        int i = property.indexOf('[');
        int li = property.indexOf(']');
        if (i == 0 && li > -1) {
            String propertyIndex = property.substring(1, li);
            String propertyRest = property.substring(li + 1);
            Object container = containerGet.get();
            if (StringUtils.isDigits(propertyIndex)) {
                int number = Integer.parseInt(propertyIndex);
                List list;
                if (container instanceof List<?> theList) {
                    list = theList;
                } else {
                    list = new ArrayList<>(10);
                    containerSet.accept(list);
                }
                fill(list, number, null);

                expandProperty(propertyRest, val -> list.set(number, val), () -> list.get(number), actualValue);
            } else {
                Map map;
                if (container instanceof Map theMap) {
                    map = theMap;
                } else {
                    map = new LinkedHashMap(10);
                    containerSet.accept(map);
                }

                expandProperty(propertyRest, val -> map.put(propertyIndex, val), () -> map.get(propertyIndex), actualValue);
            }
        } else if (property.startsWith(".")) {
            String propertyName;
            String propertyRest;
            if (i > -1) {
                propertyName = property.substring(1, i);
                propertyRest = property.substring(i);
            } else {
                propertyName = property.substring(1);
                propertyRest = "";
            }
            Object v = containerGet.get();
            Map map;
            if (v instanceof Map theMap) {
                map = theMap;
            } else {
                map = new LinkedHashMap(10);
                containerSet.accept(map);
            }
            expandProperty(propertyRest, val -> map.put(propertyName, val), () -> map.get(propertyName), actualValue);
        }
    }

    private void collapseProperty(
        String originalProperty,
        String prefix,
        Map<String, DefaultPropertyEntry> entries,
        Object value,
        PropertySource.Origin origin,
        long order) {
        if (value instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry: map.entrySet()) {
                Object key = entry.getKey();
                if (key instanceof CharSequence charSequence) {
                    collapseProperty(originalProperty, prefix + "." + charSequence, entries, entry.getValue(), origin, order);
                }
            }
            return;
        }
        if (value instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                Object item = list.get(i);
                if (item != null) {
                    collapseProperty(originalProperty, prefix + "[" + i + "]", entries, item, origin, order);
                }
            }
        }
        entries.put(prefix, new DefaultPropertyEntry(
            prefix,
            value,
            originalProperty,
            origin,
            order
        ));
    }

    /**
     * @param name        The name
     * @param allowCreate Whether allows creation
     * @param propertyCatalog The string convention
     * @return The map with the resolved entries for the name
     */
    @Nullable
    protected final Map<String, DefaultPropertyEntry> resolveEntriesForKey(String name, boolean allowCreate, @Nullable PropertyCatalog propertyCatalog) {
        if (allowCreate) {
            // Writes go to the state being built, which is the published one outside of a refresh.
            // The lock guards the read of `writeState`; every write path already holds it, and the
            // lock is reentrant, so this only ever matters to an external caller that does not.
            synchronized (catalogLock) {
                return resolveEntriesForKey(writeState, name, true, propertyCatalog);
            }
        }
        return resolveEntriesForKey(readState(), name, propertyCatalog);
    }

    @Nullable
    private Map<String, DefaultPropertyEntry> resolveEntriesForKey(ResolverState resolverState, String name, @Nullable PropertyCatalog propertyCatalog) {
        return resolveEntriesForKey(resolverState, name, false, propertyCatalog);
    }

    @SuppressWarnings("MagicNumber")
    @Nullable
    private Map<String, DefaultPropertyEntry> resolveEntriesForKey(ResolverState resolverState, String name, boolean allowCreate, @Nullable PropertyCatalog propertyCatalog) {
        return resolveEntriesForKey(resolverState, name, allowCreate, propertyCatalog, 5);
    }

    @SuppressWarnings("MagicNumber")
    @Nullable
    private Map<String, DefaultPropertyEntry> resolveEntriesForKey(ResolverState resolverState, String name, boolean allowCreate, @Nullable PropertyCatalog propertyCatalog, int initialCapacity) {
        if (name.isEmpty()) {
            return null;
        }
        char firstChar = name.charAt(0);
        if (isAsciiLetter(firstChar)) {
            final Map<String, DefaultPropertyEntry>[] catalog = getCatalog(resolverState, propertyCatalog);
            int index = firstChar - 65;
            Map<String, DefaultPropertyEntry> entries = catalog[index];
            if (allowCreate && entries == null) {
                entries = LinkedHashMap.newLinkedHashMap(initialCapacity);
                catalog[index] = entries;
            } else if (allowCreate && resolverState.sharedMaps != null && !resolverState.sharedMaps.isEmpty() && resolverState.sharedMaps.remove(entries)) {
                // A map that a copy shares with the published state is copied before the copy writes into it. A start's
                // copy usually shares none, as it starts from nothing, and skips the lookup for each of its writes.
                entries = new LinkedHashMap<>(entries);
                catalog[index] = entries;
            }
            return entries;
        }
        return null;
    }

    /**
     * Obtain a property catalog.
     * @param resolverState The state to read the catalog from
     * @param propertyCatalog The catalog
     * @return The catalog
     */
    private Map<String, DefaultPropertyEntry>[] getCatalog(ResolverState resolverState, @Nullable PropertyCatalog propertyCatalog) {
        propertyCatalog = propertyCatalog != null ? propertyCatalog : PropertyCatalog.GENERATED;
        return switch (propertyCatalog) {
            case RAW -> resolverState.rawCatalog;
            case NORMALIZED -> resolverState.nonGenerated;
            default -> resolverState.catalog;
        };
    }

    /**
     * Returns a number that changes whenever the properties may have changed: when a property
     * source is processed, the caches are reset or the properties are refreshed. While it is
     * unchanged, a property lookup or the resolution of a placeholder that only refers to
     * properties returns what it returned before, so a value derived from them can be reused.
     * A caller reads the revision <i>before</i> it reads the properties, and reuses the value only
     * while the revision is the same.
     *
     * @return The revision of the properties
     * @since 5.3.0
     */
    @Internal
    public long getRevision() {
        return revision.get();
    }

    /**
     * Subclasses can override to reset caches.
     */
    protected void resetCaches() {
        ResolverState currentState = readState();
        // the values cached before, and the ones a lookup that read the catalogs before caches after, are not used
        currentState.revision.addAndGet(2);
        if (!currentState.containsCache.isEmpty()) {
            currentState.containsCache.clear();
        }
        if (!currentState.containsPropertiesCache.isEmpty()) {
            currentState.containsPropertiesCache.clear();
        }
        if (!currentState.resolvedValueCache.isEmpty()) {
            currentState.resolvedValueCache.clear();
        }
        if (!currentState.placeholderResolutionCache.isEmpty()) {
            currentState.placeholderResolutionCache.clear();
        }
        if (refreshingThread == null) {
            // the caches of a replacement being refreshed are not the published ones
            revision.incrementAndGet();
        }
    }

    /**
     * Resets the caches, and forgets what the expressions of the properties have resolved to, as a
     * property source added to or removed from a running environment does.
     */
    void resetCachesAndRememberedValues() {
        // Forgotten before the revision changes: a lookup that reads the new revision then finds the
        // values forgotten, so what it caches for that revision is what is remembered again.
        readState().rememberedValues.clear();
        resetCaches();
    }

    /**
     * Resolves the placeholders of a property's text, with the memory of its expressions.
     *
     * @param resolverState  The state the text was read from
     * @param text           The text
     * @param place          Where the text was found: the name it was looked up by, a {@link ListElement} or a {@link MapValue}
     * @param lookupRevision The revision read before the catalogs
     * @return The text with its placeholders resolved
     */
    private Object resolvePlaceholders(ResolverState resolverState, String text, Object place, long lookupRevision) {
        if (propertyPlaceholderResolver instanceof DefaultPropertyPlaceholderResolver placeholderResolver) {
            return placeholderResolver.resolveRequiredPlaceholdersObject(text, (placeholder, expression) ->
                value -> remember(resolverState, place, text, new ExpressionPosition(placeholder, expression), value, lookupRevision));
        }
        return propertyPlaceholderResolver.resolveRequiredPlaceholdersObject(text);
    }

    /**
     * What an expression of a property's text resolves to, the value remembered for it if there is one.
     *
     * <p>Some expressions, such as {@code random.port}, resolve to another value every time, and the
     * cache of resolved values is not used after a property source is processed. A property source
     * that reads such a value while the property sources are being processed would be left with one
     * that no later lookup returns. So the resolvers of such expressions, the
     * {@link RememberingPropertyExpressionResolver}s, remember what an expression has resolved to
     * here, with the text, by the place the text was found at and the position of the expression in
     * it. It is used again for as long as a lookup finds the same text there. The other expressions
     * of the text, such as the property that {@code http://${app.host}:${random.port}/} names, are
     * resolved as before, by every lookup that does not find the value cached.</p>
     *
     * <p>A lookup that read the text before a property source replaced it can finish after a later
     * lookup has remembered the replacement. Like the caches, the memory only takes a text from a
     * lookup that has read the catalogs as they still are, or from the thread that is changing them,
     * which holds their lock and so reads them as they are. It also takes it when nothing is
     * remembered at the place: what is remembered for a text is only used by a lookup that finds the
     * same text.</p>
     *
     * @param resolverState  The state the text was read from
     * @param place          Where the text was found, see {@link #resolvePlaceholders(ResolverState, String, Object, long)}
     * @param text           The text
     * @param position       The position of the expression in the text
     * @param value          Resolves the expression
     * @param lookupRevision The revision read before the catalogs
     * @return What the expression resolves to
     */
    private Object remember(ResolverState resolverState, Object place, String text, ExpressionPosition position,
                            Supplier<Object> value, long lookupRevision) {
        RememberedText remembered = resolverState.rememberedValues.get(place);
        if (remembered != null && remembered.text().equals(text)) {
            Object rememberedValue = remembered.values().get(position);
            if (rememberedValue != null) {
                return rememberedValue;
            }
        }
        Object resolved = value.get();
        boolean changingCatalogs = Thread.holdsLock(catalogLock);
        Object[] result = {resolved};
        // Checked within compute, which a lookup at the place by another thread waits for: by the time
        // another lookup can read a text that this one has not read, the revision has changed.
        resolverState.rememberedValues.compute(place, (key, earlier) -> {
            if (earlier != null && earlier.text().equals(text)) {
                // what a lookup of another thread may have remembered for the expression meanwhile
                Object other = earlier.values().putIfAbsent(position, resolved);
                if (other != null) {
                    result[0] = other;
                }
                return earlier;
            }
            boolean current = earlier == null
                || changingCatalogs
                || ((lookupRevision & 1) == 0 && resolverState.revision.get() == lookupRevision);
            if (!current) {
                return earlier;
            }
            Map<ExpressionPosition, Object> values = new ConcurrentHashMap<>(2);
            values.put(position, resolved);
            return new RememberedText(text, values);
        });
        return result[0];
    }

    /**
     * Reads a cached value.
     *
     * @param cache          The cache
     * @param key            The key
     * @param lookupRevision The revision read before the catalogs
     * @param <K>            The key type
     * @return The value cached for the revision, or {@code null}
     */
    private static <K> @Nullable Object cached(Map<K, CachedValue> cache, K key, long lookupRevision) {
        if ((lookupRevision & 1) != 0) {
            return null;
        }
        CachedValue cached = cache.get(key);
        return cached != null && cached.revision() == lookupRevision ? cached.value() : null;
    }

    /**
     * Caches a value read from the catalogs.
     *
     * @param cache          The cache
     * @param key            The key
     * @param value          The value
     * @param lookupRevision The revision read before the catalogs
     * @param <K>            The key type
     */
    private static <K> void cache(Map<K, CachedValue> cache, K key, Object value, long lookupRevision) {
        if ((lookupRevision & 1) == 0) {
            cache.put(key, new CachedValue(lookupRevision, value));
        }
    }

    private void processSubmapKey(Map<String, Object> map, String key, Object value, @Nullable StringConvention keyConvention) {
        int index = key.indexOf('.');
        final boolean hasKeyConvention = keyConvention != null;
        if (index == -1) {
            key = hasKeyConvention ? keyConvention.format(key) : key;
            map.put(key, value);
        } else {

            String mapKey = key.substring(0, index);
            mapKey = hasKeyConvention ? keyConvention.format(mapKey) : mapKey;
            if (!map.containsKey(mapKey)) {
                map.put(mapKey, new LinkedHashMap<>());
            }
            final Object v = map.get(mapKey);
            if (v instanceof Map) {
                Map<String, Object> nestedMap = (Map<String, Object>) v;
                String nestedKey = key.substring(index + 1);
                processSubmapKey(nestedMap, nestedKey, value, keyConvention);
            } else {
                map.put(mapKey, v);
            }
        }
    }

    private String normalizeName(String name) {
        return name.replace('-', '.');
    }

    /**
     * Resolves the placeholders of a value.
     *
     * @param resolverState The state the value was read from, which the properties the
     *                      placeholders name are read from too
     * @param value         The value
     * @return The value with its placeholders resolved
     */
    private Object resolvePlaceHoldersIfNecessary(ResolverState resolverState, Object value) {
        return resolvePlaceHoldersIfNecessary(resolverState, value, null, 0);
    }

    /**
     * Resolves the placeholders of a value. The expressions that remember what they resolve to,
     * such as the random ones, keep it for the place the text was found at.
     *
     * @param resolverState  The state the value was read from, which the properties the
     *                       placeholders name are read from too
     * @param value          The value
     * @param place          Where the value was found: the name it was looked up by, a {@link ListElement}
     *                       or a {@link MapValue}; {@code null} if nothing is remembered
     * @param lookupRevision The revision read before the catalogs
     * @return The value with its placeholders resolved
     */
    private Object resolvePlaceHoldersIfNecessary(ResolverState resolverState, Object value, @Nullable Object place, long lookupRevision) {
        if (value instanceof CharSequence) {
            String str = value.toString();
            if (str.contains(propertyPlaceholderResolver.getPrefix())) {
                return onState(resolverState, () -> place != null
                    ? resolvePlaceholders(resolverState, str, place, lookupRevision)
                    : propertyPlaceholderResolver.resolveRequiredPlaceholdersObject(str));
            }
            // without a placeholder there is nothing to resolve
            return str;
        } else if (value instanceof List<?> list) {
            List<?> newList = new ArrayList<>(list);
            final ListIterator i = newList.listIterator();
            while (i.hasNext()) {
                Object elementPlace = place != null ? new ListElement(place, i.nextIndex()) : null;
                final Object o = i.next();
                if (o instanceof CharSequence) {
                    i.set(resolvePlaceHoldersIfNecessary(resolverState, o, elementPlace, lookupRevision));
                } else if (o instanceof Map<?,?> submap) {
                    Map<Object, Object> newMap = CollectionUtils.newLinkedHashMap(submap.size());
                    for (Map.Entry<?, ?> entry : submap.entrySet()) {
                        final Object k = entry.getKey();
                        final Object v = entry.getValue();
                        Object valuePlace = elementPlace != null ? new MapValue(elementPlace, k) : null;
                        newMap.put(k, resolvePlaceHoldersIfNecessary(resolverState, v, valuePlace, lookupRevision));
                    }
                    i.set(newMap);
                }
            }
            value = newList;
        }
        return value;
    }

    private void fill(List list, int toIndex, @Nullable Object value) {
        if (toIndex >= list.size()) {
            for (int i = list.size(); i <= toIndex; i++) {
                list.add(i, value);
            }
        }
    }

    @Override
    public void close() throws Exception {
        if (propertyPlaceholderResolver instanceof AutoCloseable autoCloseable) {
            autoCloseable.close();
        }
    }

    /**
     * Collects the properties below a name under flat keys, so that {@code {foo={bar=1}}} becomes
     * {@code {foo.bar=1}}. The last one written is added first and is not replaced, so that a value it
     * overrides is not resolved: that value can hold a placeholder that has no value.
     */
    private final class FlatMap {

        private final LinkedHashMap<Object, Object> values = new LinkedHashMap<>();
        // the placeholders whose maps are being added
        private final Set<Object> expanding = new HashSet<>();
        private final ResolverState resolverState;
        private final String name;
        private final @Nullable StringConvention keyConvention;
        private final long lookupRevision;

        FlatMap(ResolverState resolverState, String name, @Nullable StringConvention keyConvention, long lookupRevision) {
            this.resolverState = resolverState;
            this.name = name;
            this.keyConvention = keyConvention;
            this.lookupRevision = lookupRevision;
        }

        /**
         * Adds the entries below the name, the last one written first.
         *
         * @param entries The entries
         * @param after   The order of the entry that those to add were written after
         */
        void addEntries(Map<String, DefaultPropertyEntry> entries, long after) {
            List<DefaultPropertyEntry> written = new ArrayList<>();
            for (DefaultPropertyEntry entry : entries.values()) {
                if (entry.order() > after && entry.property().startsWith(name)) {
                    written.add(entry);
                }
            }
            written.sort(Comparator.comparingLong(DefaultPropertyEntry::order).reversed());
            for (DefaultPropertyEntry entry : written) {
                String key = relativeKey(entry);
                if (key != null) {
                    add(key, entry.value());
                }
            }
        }

        void addMap(String path, Map<?, ?> map) {
            List<Map.Entry<?, ?>> written = new ArrayList<>(map.entrySet());
            for (Map.Entry<?, ?> entry : written.reversed()) {
                // a key at the top is kept as it is, since it may not be a string
                Object key = entry.getKey();
                add(path.isEmpty() ? key : path + key, entry.getValue());
            }
        }

        /**
         * @param entry The entry of a property that starts with the name
         * @return The key of the property in the flat map, or {@code null} if it has none
         */
        private @Nullable String relativeKey(DefaultPropertyEntry entry) {
            String property = entry.property();
            int start = name.length();
            if (property.length() <= start + 1) {
                return null;
            }
            // the brackets are an index if the property was written with one, else they are from a key of a map
            boolean indexed = entry.raw().indexOf('[') > -1;
            char separator = property.charAt(start);
            if (separator != '.' && (separator != '[' || !indexed)) {
                return null;
            }
            if (!indexed) {
                return property.substring(start + 1);
            }
            // foo[bar] is the same value as foo.bar, but the index of a list stays
            StringBuilder key = new StringBuilder(property.length() - start);
            int from = start;
            int open;
            while ((open = property.indexOf('[', from)) > -1) {
                int close = property.indexOf(']', open);
                if (close == -1) {
                    break;
                }
                String index = property.substring(open + 1, close);
                key.append(property, from, open);
                from = close + 1;
                if (!StringUtils.isDigits(index)) {
                    key.append('.').append(index);
                } else if (open == start) {
                    // an element of the property itself, which is a list
                    return null;
                } else {
                    key.append(property, open, from);
                }
            }
            return key.append(property, from, property.length()).substring(1);
        }

        private void add(Object key, @Nullable Object value) {
            if (value instanceof Map<?, ?> nested) {
                addMap(key + ".", nested);
                return;
            }
            // the complete key is formatted, once
            Object formatted = keyConvention != null && key instanceof CharSequence ? keyConvention.format(key.toString()) : key;
            if (values.containsKey(formatted)) {
                return;
            }
            // resolved for the name of the property, as a lookup of it does, so that both see the same random value
            Object resolved = resolvePlaceHoldersIfNecessary(resolverState, value, name + '.' + key, lookupRevision);
            // a map can hold the placeholder that stands for it, which is not expanded again
            if (resolved instanceof Map<?, ?> nested && expanding.add(value)) {
                addMap(key + ".", nested);
                expanding.remove(value);
            } else {
                values.putFirst(formatted, resolved);
            }
        }
    }

    /**
     * The mutable state of the resolver: the property catalogs and the caches derived from them.
     * Holding them together means a refresh can build a replacement without touching what lookups
     * are reading, and publish it with a single write to {@link #state}. A lookup racing with that
     * switch keeps reading the state it started from, so a value it computes from the previous
     * catalogs is cached against those catalogs rather than leaking into the new ones.
     */
    private static final class ResolverState {

        /**
         * Changed by every change of the catalogs of this state the caches are filled from: a property source
         * processed into them, or the caches reset. It is odd while a property source is being processed, and
         * lookups neither read nor fill the caches then. A cached value is kept with the revision read before the
         * catalogs, and is only used while the revision is the same, so a lookup that read the catalogs before a
         * change cannot leave its value for the lookups after it. A refresh publishes another state, with its own
         * revision and caches: the values cached from the catalogs it publishes stay valid.
         */
        private final AtomicLong revision = new AtomicLong();

        // properties are stored in an array of maps organized by character in the alphabet
        // this allows optimization of searches by prefix
        @SuppressWarnings("MagicNumber")
        private static final int CATALOG_SIZE = 58;

        private final @Nullable Map<String, DefaultPropertyEntry>[] catalog = new Map[CATALOG_SIZE];
        private final @Nullable Map<String, DefaultPropertyEntry>[] rawCatalog = new Map[CATALOG_SIZE];
        private final @Nullable Map<String, DefaultPropertyEntry>[] nonGenerated = new Map[CATALOG_SIZE];
        // Base names whose RAW aggregate the RAW catalog owns outright and may therefore expand in
        // place. A bare key stores its value by reference and clears the name; the next indexed key
        // targeting that base copies the value once and records it here. Guarded by `catalogLock`.
        private final Set<String> rawOwnedBases = new HashSet<>();
        /**
         * For a copy of a published state, see {@link PropertySourcePropertyResolver#addToCopy(Runnable)}: the first-letter maps it
         * still shares with the published state, which it copies before it writes into them.
         * {@code null} for a state that is not a copy.
         */
        private final @Nullable Set<Map<String, DefaultPropertyEntry>> sharedMaps;

        private final Map<String, CachedValue> containsCache = new ConcurrentHashMap<>(20);
        private final Map<String, CachedValue> containsPropertiesCache = new ConcurrentHashMap<>(20);
        /**
         * Cache for values <i>before</i> conversion. This avoids recomputing placeholders. What
         * expressions such as {@code ${random.port}} resolve to is kept in
         * {@link #rememberedValues} as well, which keeps them stable for the lookups of a property.
         */
        private final Map<String, CachedValue> placeholderResolutionCache = new ConcurrentHashMap<>(20);
        /**
         * What the {@link RememberingPropertyExpressionResolver}s have resolved the expressions of
         * the texts to, by the place the text was found at: the name it was looked up by, a
         * {@link ListElement} or a {@link MapValue}. Unlike the caches it is kept when a property
         * source is processed. It holds one entry per looked-up name, or place in a list, whose text
         * holds, or held, such an expression. A refresh publishes another state, so the expressions
         * are resolved again after a refresh.
         */
        private final Map<Object, RememberedText> rememberedValues;
        /**
         * Cache for values <i>after</i> conversion.
         */
        private final Map<ConversionCacheKey, CachedValue> resolvedValueCache = new ConcurrentHashMap<>(20);
        /**
         * The snapshot of the start or the refresh that last started to process its property sources into these
         * catalogs. Guarded by the monitor of {@code catalogLock}, the lock object of the resolver.
         */
        private @Nullable RegistrySnapshot pendingSnapshot;
        /**
         * The snapshot of the start or the refresh that processed all of its property sources into these
         * catalogs, in their order, and was the last to start to. Catalogs that are new or reset have none, and a
         * start or a refresh clears it when it starts to process into them. It keeps the property sources it
         * holds reachable while these catalogs, or copies of them, are published: one removed since stays
         * referenced until the next refresh or stop. Guarded by the monitor of {@code catalogLock}, the lock
         * object of the resolver.
         */
        private @Nullable RegistrySnapshot processedSnapshot;

        ResolverState() {
            rememberedValues = new ConcurrentHashMap<>(4);
            sharedMaps = null;
        }

        /**
         * A copy of a published state, which shares its first-letter maps until it writes into them,
         * and the values remembered for its expressions. The caches start empty, as a property source
         * processed into the published state leaves them. It keeps the snapshots of the published
         * state: the catalogs it holds are the same ones, written on.
         *
         * @param published The published state
         */
        ResolverState(ResolverState published) {
            System.arraycopy(published.catalog, 0, catalog, 0, CATALOG_SIZE);
            System.arraycopy(published.rawCatalog, 0, rawCatalog, 0, CATALOG_SIZE);
            System.arraycopy(published.nonGenerated, 0, nonGenerated, 0, CATALOG_SIZE);
            rememberedValues = published.rememberedValues;
            sharedMaps = Collections.newSetFromMap(new IdentityHashMap<>());
            addMaps(sharedMaps, catalog);
            addMaps(sharedMaps, rawCatalog);
            addMaps(sharedMaps, nonGenerated);
            rawOwnedBases.addAll(published.rawOwnedBases);
            // a start that is processing into the published state goes on into the copy once it is published
            pendingSnapshot = published.pendingSnapshot;
            processedSnapshot = published.processedSnapshot;
        }

        private static void addMaps(Set<Map<String, DefaultPropertyEntry>> maps, @Nullable Map<String, DefaultPropertyEntry>[] catalog) {
            for (Map<String, DefaultPropertyEntry> entries : catalog) {
                if (entries != null) {
                    maps.add(entries);
                }
            }
        }
    }

    /**
     * The registered property sources that a start or a refresh of an environment took and processes, by
     * identity.
     *
     * @param number          Which snapshot it is
     * @param propertySources The property sources
     */
    record RegistrySnapshot(long number, Set<PropertySource> propertySources) {
    }

    /**
     * What the expressions of a text have resolved to.
     *
     * @param text   The text
     * @param values What its expressions have resolved to, by their position in the text
     */
    private record RememberedText(String text, Map<ExpressionPosition, Object> values) {
    }

    /**
     * The position of an expression in a text.
     *
     * @param placeholder The index of its placeholder among the segments of the text
     * @param expression  Its index among the expressions of the placeholder
     */
    private record ExpressionPosition(int placeholder, int expression) {
    }

    /**
     * The place of an element of a list, the key of what its expressions have resolved to.
     *
     * @param list  The place of the list
     * @param index The index of the element
     */
    private record ListElement(Object list, int index) {
    }

    /**
     * The place of a value of a map, the key of what its expressions have resolved to.
     *
     * @param map The place of the map
     * @param key The key of the value, compared with {@code equals}
     */
    private record MapValue(Object map, @Nullable Object key) {
    }

    /**
     * A cached value and the revision it was read for.
     *
     * @param revision The revision read before the catalogs
     * @param value    The value
     */
    private record CachedValue(long revision, Object value) {
    }

    private record ConversionCacheKey(String name, Class<?> requiredType) {

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof ConversionCacheKey that)) {
                return false;
            }
            return requiredType == that.requiredType && Objects.equals(name, that.name);
        }

        @Override
        public int hashCode() {
            return 31 * name.hashCode() + System.identityHashCode(requiredType);
        }
    }
}
