/*
 * Copyright 2017-2023 original authors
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

import io.micronaut.context.ApplicationContextConfiguration;
import io.micronaut.context.PropertyResolverDelegate;
import io.micronaut.context.env.yaml.YamlPropertySourceLoader;
import io.micronaut.context.exceptions.ConfigurationException;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.convert.DefaultMutableConversionService;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.io.ResourceConflictException;
import io.micronaut.core.io.ResourceDuplicateException;
import io.micronaut.core.io.ResourceLoadStrategy;
import io.micronaut.core.io.ResourceLoadStrategyType;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.io.ResourceResolver;
import io.micronaut.core.io.file.DefaultFileSystemResourceLoader;
import io.micronaut.core.io.file.FileSystemResourceLoader;
import io.micronaut.core.io.scan.AnnotationScanner;
import io.micronaut.core.io.scan.BeanIntrospectionScanner;
import io.micronaut.core.io.scan.ClassPathResourceLoader;
import io.micronaut.core.io.service.SoftServiceLoader;
import io.micronaut.core.naming.NameUtils;
import io.micronaut.core.order.OrderUtil;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.value.PropertyCatalog;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.inject.BeanConfiguration;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.helpers.NOPLogger;

import java.io.ByteArrayInputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.lang.annotation.Annotation;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * <p>The default implementation of the {@link Environment} interface. Configures a named environment.</p>
 *
 * @author Graeme Rocher
 * @author rvanderwerf
 * @since 1.0
 */
@Internal
final class DefaultEnvironment implements Environment, PropertyResolverDelegate {

    private static final String FILE_SEPARATOR = ",";
    private static final List<String> DEFAULT_CONFIG_LOCATIONS = Arrays.asList(ClassPathResourceLoader.PREFIX + "/", FileSystemResourceLoader.PREFIX + "config/");
    private static final String ENV_PROPERTY_SOURCES_KEY = "MICRONAUT_CONFIG_FILES";
    private static final String CLASSPATH_ALL_PREFIX = "classpath*:";

    private final Logger log;
    private final boolean logEnabled;
    private final ClassPathResourceLoader resourceLoader;
    private final MutableConversionService mutableConversionService;
    private final String applicationName;
    private final Set<String> names;
    private final ClassLoader classLoader;
    private final Collection<String> packages = Collections.synchronizedSet(CollectionUtils.newLinkedHashSet(10));
    private final AnnotationScanner annotationScanner;
    private final Collection<String> configurationIncludes = new HashSet<>(3);
    private final Collection<String> configurationExcludes = new HashSet<>(3);
    @Nullable
    @SuppressWarnings("java:S3077") // evaluatePropertySourceLoaders returns an immutable List.copyOf, published once under double checked locking
    private volatile Collection<PropertySourceLoader> propertySourceLoaderList;
    private final Map<String, PropertySourceLoader> loaderByFormatMap = Collections.synchronizedMap(CollectionUtils.newLinkedHashMap(10));
    private final Map<String, Boolean> presenceCache = new ConcurrentHashMap<>();
    private final ApplicationContextConfiguration configuration;
    private final Collection<String> configLocations;
    private final PropertySourcePropertyResolver propertyPlaceholderResolver;
    private final PropertyResolver propertyResolver;

    private final List<PropertySource> refreshablePropertySources = new ArrayList<>(10);
    private final Map<String, PropertySource> propertySources = Collections.synchronizedMap(CollectionUtils.newLinkedHashMap(10));
    private final Collection<PropertySourcesLocator> propertySourcesLocators;

    private final AtomicBoolean running = new AtomicBoolean(false);
    /**
     * The start or the refresh that reads the property sources, {@code null} if none does. A refresh
     * takes the place of a start that is reading, which then leaves the properties to the refresh.
     */
    private final AtomicReference<@Nullable Object> reading = new AtomicReference<>();
    /**
     * The configuration files the last read of the property sources looked for, published when the read ends.
     */
    private volatile Set<String> configurationFiles = Set.of(); // NOSONAR java:S3077 published whole; the set is immutable
    /**
     * The configuration files the read in progress has looked for so far. A start and a refresh that
     * overtakes it can both record files here.
     */
    private volatile Set<String> readingFiles = ConcurrentHashMap.newKeySet(); // NOSONAR java:S3077 a concurrent set
    /**
     * While a refresh runs, what {@link #addPropertySource(PropertySource)} and
     * {@link #removePropertySource(PropertySource)} have changed since it started. A refresh that
     * fails puts back the property sources it started with, and then these changes. Guarded by
     * the monitor of {@link #propertySources}.
     */
    private @Nullable RefreshChanges changedWhileRefreshing;
    /**
     * How many snapshots of the registered property sources starts and refreshes have taken. Guarded by the
     * monitor of {@link #propertySources}, which an add holds to register a property source and a read holds to
     * take its snapshot, so one always comes before the other.
     */
    private long registrySnapshots;

    // For configuration maps, sets with low access - it's enough to use Collections.synchronized

    /**
     * Construct a new environment for the given configuration.
     *
     * @param configuration The configuration
     */
    public DefaultEnvironment(ApplicationContextConfiguration configuration) {
        this.logEnabled = configuration.isEnvironmentLoggingEnabled();
        this.log = logEnabled ? LoggerFactory.getLogger(DefaultEnvironment.class) : NOPLogger.NOP_LOGGER;
        MutableConversionService conversionService = configuration.getConversionService().orElseGet(MutableConversionService::create);
        this.propertyPlaceholderResolver = new PropertySourcePropertyResolver(
            conversionService,
            logEnabled,
            configuration.getClassLoader()
        );
        this.applicationName = configuration.getApplicationName();
        if (applicationName.isBlank()) {
            throw new ConfigurationException("Application name cannot be blank");
        }
        this.propertyResolver = propertyPlaceholderResolver;
        this.mutableConversionService = conversionService;
        this.configuration = configuration;
        this.resourceLoader = configuration.getResourceLoader();
        this.classLoader = configuration.getClassLoader();
        this.annotationScanner = new BeanIntrospectionScanner(classLoader);
        DefaultEnvironmentAndPackageDeducer deducer = new DefaultEnvironmentAndPackageDeducer(log, configuration);
        EnvironmentNamesDeducer environmentNamesDeducer = configuration.getEnvironmentNamesDeducer();
        if (environmentNamesDeducer == null) {
            environmentNamesDeducer = deducer;
        }
        EnvironmentPackagesDeducer packagesDeducer = configuration.getPackageDeducer();
        if (packagesDeducer == null) {
            packagesDeducer = deducer;
        }
        this.names = environmentNamesDeducer.deduceEnvironmentNames();
        if (!names.isEmpty()) {
            log.info("Established active environments: {}", names);
        }
        this.packages.addAll(packagesDeducer.deducePackages());
        List<String> configLocations = configuration.getOverrideConfigLocations() == null
            ? new ArrayList<>(DEFAULT_CONFIG_LOCATIONS)
            : new ArrayList<>(configuration.getOverrideConfigLocations());
        // Search config locations in reverse order
        Collections.reverse(configLocations);
        this.configLocations = configLocations;
        this.propertySourcesLocators = configuration.getPropertySourcesLocators();
    }

    boolean isLoggingEnabled() {
        return logEnabled;
    }

    @Override
    public PropertyResolver delegate() {
        return propertyResolver;
    }

    @Override
    public boolean isPresent(String className) {
        return presenceCache.computeIfAbsent(className, s -> ClassUtils.isPresent(className, classLoader));
    }

    @Override
    public PropertyPlaceholderResolver getPlaceholderResolver() {
        return propertyPlaceholderResolver.propertyPlaceholderResolver;
    }

    @Override
    public Stream<Class<?>> scan(Class<? extends Annotation> annotation) {
        return annotationScanner.scan(annotation, getPackages());
    }

    @Override
    public Stream<Class<?>> scan(Class<? extends Annotation> annotation, String... packages) {
        return annotationScanner.scan(annotation, packages);
    }

    @Override
    public ClassLoader getClassLoader() {
        return classLoader;
    }

    @Override
    public boolean isActive(BeanConfiguration configuration) {
        String name = configuration.getName();
        return !configurationExcludes.contains(name) && (configurationIncludes.isEmpty() || configurationIncludes.contains(name));
    }

    @Override
    public DefaultEnvironment addPropertySource(PropertySource propertySource) {
        long snapshotsWhenRegistered;
        synchronized (propertySources) {
            internalAddPropertySource(propertySource);
            noteChangeWhileRefreshing(propertySource.getName(), propertySource);
            snapshotsWhenRegistered = registrySnapshots;
        }
        if (isRunning() && reading.get() == null) {
            propertyPlaceholderResolver.resetCachesAndRememberedValues();
            propertyPlaceholderResolver.processAddedPropertySource(propertySource, propertySource.getConvention(), snapshotsWhenRegistered);
        }
        return this;
    }

    @Override
    public Environment removePropertySource(PropertySource propertySource) {
        synchronized (propertySources) {
            propertySources.remove(propertySource.getName());
            noteChangeWhileRefreshing(propertySource.getName(), null);
        }
        if (isRunning() && reading.get() == null) {
            propertyPlaceholderResolver.resetCachesAndRememberedValues();
        }
        return this;
    }

    /**
     * Notes, while a refresh runs, what a name is registered with after a change. Called with the
     * monitor of {@link #propertySources} held.
     *
     * @param name   The name of the property source
     * @param source The property source registered by that name, {@code null} when it was removed
     */
    private void noteChangeWhileRefreshing(String name, @Nullable PropertySource source) {
        RefreshChanges changes = changedWhileRefreshing;
        if (changes != null) {
            changes.note(name, source);
        }
    }

    @Override
    public Environment addPackage(String pkg) {
        if (!this.packages.contains(pkg)) {
            this.packages.add(pkg);
        }
        return this;
    }

    @Override
    public Environment addConfigurationExcludes(@Nullable String... names) {
        if (names != null) {
            configurationExcludes.addAll(Arrays.asList(names));
        }
        return this;
    }

    @Override
    public Environment addConfigurationIncludes(String... names) {
        if (names != null) {
            configurationIncludes.addAll(Arrays.asList(names));
        }
        return this;
    }

    @Override
    public Collection<String> getPackages() {
        return Collections.unmodifiableCollection(packages);
    }

    @Override
    public Set<String> getActiveNames() {
        return this.names;
    }

    @Override
    public Collection<PropertySource> getPropertySources() {
        // A copy taken under the monitor of the map: property sources are added and removed while
        // the environment runs, and iterating a view of the map would then fail
        synchronized (propertySources) {
            return List.copyOf(propertySources.values());
        }
    }

    @Override
    public Environment start() {
        if (running.compareAndSet(false, true)) {
            log.debug("Starting environment {} for active names {}", this, getActiveNames());
            readProperties();
        }
        return this;
    }

    private void readProperties() {
        Object read = new Object();
        if (reading.compareAndSet(null, read)) {
            try {
                long refreshes;
                synchronized (propertyPlaceholderResolver.catalogLock()) {
                    if (reading.get() != read) {
                        // a refresh has read the property sources since, or a stop has dropped them
                        return;
                    }
                    refreshes = propertyPlaceholderResolver.publishedRefreshes();
                }
                loadProperties(refreshes);
            } finally {
                // under the lock, as a refresh that fails puts back the read it took the place of
                synchronized (propertyPlaceholderResolver.catalogLock()) {
                    reading.compareAndSet(read, null);
                }
            }
        }
    }

    private void dropProperties() {
        for (PropertySource refreshable : refreshablePropertySources) {
            propertySources.remove(refreshable.getName());
        }
        propertyPlaceholderResolver.reset();
    }

    private void refreshProperties() {
        // Rebuild into a replacement catalog and publish it in one step, so a concurrent lookup
        // sees the properties either as they were before the refresh or as they are after it.
        propertyPlaceholderResolver.refresh(() -> {
            Map<String, PropertySource> previousSources;
            RefreshChanges changes;
            synchronized (propertySources) {
                if (changedWhileRefreshing != null && reading.get() != null) {
                    // Called by code that a refresh on this thread runs while it reads. Dropping what that
                    // refresh has read so far would leave it to publish only the rest.
                    return;
                }
                previousSources = new LinkedHashMap<>(propertySources);
                changes = new RefreshChanges(previousSources);
                changedWhileRefreshing = changes;
            }
            List<PropertySource> previousRefreshable = new ArrayList<>(refreshablePropertySources);
            // A start may be reading the property sources, on another thread or on this one. This refresh
            // reads them all itself rather than publish the catalog it has emptied, and the start stops once
            // it finds that a refresh has published. If this refresh fails, the start goes on.
            Object read = new Object();
            Object overtaken = reading.getAndSet(read);
            Set<String> overtakenFiles = readingFiles;
            boolean completed = false;
            try {
                dropProperties();
                loadProperties(propertyPlaceholderResolver.publishedRefreshes());
                completed = true;
            } finally {
                if (!completed && overtaken != null) {
                    // what the start has recorded meanwhile
                    overtakenFiles.addAll(readingFiles);
                }
                readingFiles = overtakenFiles;
                reading.compareAndSet(read, completed ? null : overtaken);
                synchronized (propertySources) {
                    changedWhileRefreshing = null;
                    if (!completed) {
                        // The resolver keeps the catalog it published when the rebuild fails. Put back the
                        // property sources that catalog was built from, so the next refresh drops and reads
                        // the same sources again, and then what addPropertySource and removePropertySource
                        // changed while the failed refresh ran, so that those changes are not undone.
                        propertySources.clear();
                        propertySources.putAll(previousSources);
                        changes.applyTo(propertySources);
                    }
                }
                if (!completed) {
                    refreshablePropertySources.clear();
                    refreshablePropertySources.addAll(previousRefreshable);
                }
            }
        });
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public Environment stop() {
        running.set(false);
        reading.set(null);
        dropProperties();
        if (mutableConversionService instanceof DefaultMutableConversionService defaultMutableConversionService) {
            defaultMutableConversionService.reset();
        }
        return this;
    }

    @Override
    public Map<String, Object> refreshAndDiff() {
        return propertyPlaceholderResolver.diff(this::refresh);
    }

    @Override
    public Environment refresh() {
        refreshProperties();
        return this;
    }

    @Override
    public Optional<InputStream> getResourceAsStream(String path) {
        return resourceLoader.getResourceAsStream(path);
    }

    @Override
    public Optional<URL> getResource(String path) {
        return resourceLoader.getResource(path);
    }

    @Override
    public Stream<URL> getResources(String path) {
        return resourceLoader.getResources(path);
    }

    @Override
    public boolean supportsPrefix(String path) {
        return resourceLoader.supportsPrefix(path);
    }

    @Override
    public ResourceLoader forBase(String basePath) {
        return resourceLoader.forBase(basePath);
    }

    /**
     * Reads the property sources and processes them. What the read shares with other reads is only
     * changed with the lock of the catalogs held, and only while no refresh has published since the
     * read began. A refresh holds that lock for its whole read, so a start that it overtakes
     * registers and publishes nothing more.
     *
     * @param refreshes The number of refreshes published when the read began
     */
    private void loadProperties(long refreshes) {
        // what the last read loaded itself, which stays refreshable if a configuration watch adds it again during this read
        Set<PropertySource> loadedBefore = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<String> locations = ConcurrentHashMap.newKeySet();
        Set<String> preExistingSourceNames;
        synchronized (propertyPlaceholderResolver.catalogLock()) {
            if (propertyPlaceholderResolver.publishedRefreshes() != refreshes) {
                return;
            }
            loadedBefore.addAll(refreshablePropertySources);
            refreshablePropertySources.clear();
            readingFiles = locations;
            synchronized (this.propertySources) {
                // copied under the monitor: another thread can add or remove a property source meanwhile
                preExistingSourceNames = new LinkedHashSet<>(this.propertySources.keySet());
            }
        }
        List<PropertySource> propertySources = new ArrayList<>(configLocations.size());
        if (configuration.isEnableDefaultPropertySources()) {
            propertySources.addAll(readPropertySourceList(applicationName));
            List<PropertySource> defaultPropertySources = new ArrayList<>(4);
            addDefaultPropertySources(defaultPropertySources);
            propertySources.addAll(defaultPropertySources);
            String propertySourcesSystemProperty = CachedEnvironment.getProperty(Environment.PROPERTY_SOURCES_KEY);
            if (propertySourcesSystemProperty != null) {
                propertySources.addAll(readPropertySourceListFromFiles(propertySourcesSystemProperty));
            }
            String propertySourcesEnv = CachedEnvironment.getenv(ENV_PROPERTY_SOURCES_KEY);
            if (propertySourcesEnv != null) {
                propertySources.addAll(readPropertySourceListFromFiles(propertySourcesEnv));
            }
        }
        // what the read takes from the registry rather than loading itself, such as a property source added meanwhile
        Set<PropertySource> registered = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<PropertySource> located = Collections.newSetFromMap(new IdentityHashMap<>());
        long snapshotNumber;
        synchronized (propertyPlaceholderResolver.catalogLock()) {
            if (propertyPlaceholderResolver.publishedRefreshes() != refreshes) {
                return;
            }
            Set<String> registeredNames = new HashSet<>();
            List<PropertySource> snapshot;
            synchronized (this.propertySources) {
                // numbered with the copy: an add that registered a property source before it leaves it to this read
                snapshotNumber = ++registrySnapshots;
                snapshot = List.copyOf(this.propertySources.values());
            }
            for (PropertySource propertySource : snapshot) {
                if (!propertySources.contains(propertySource)) {
                    propertySources.add(propertySource);
                    registered.add(propertySource);
                    registeredNames.add(propertySource.getName());
                }
            }

            // What the read took from the registry is registered already: registering it again would bring back one that
            // another thread has removed meanwhile. A registered property source keeps its name over one the read loaded.
            for (PropertySource propertySource : propertySources) {
                if (!registered.contains(propertySource) && !registeredNames.contains(propertySource.getName())) {
                    internalAddPropertySource(propertySource);
                }
            }
            // with the registration: a refresh that overtakes a start drops what the start has registered, and loads it again
            updateRefreshable(propertySources, registered, located, loadedBefore, preExistingSourceNames);
        }

        // located holds what the locators return to this read, also when the same instance is registered already
        for (PropertySourcesLocator propertySourcesLocator : propertySourcesLocators) {
            Collection<PropertySource> sources = propertySourcesLocator.load(this);
            synchronized (propertyPlaceholderResolver.catalogLock()) {
                if (propertyPlaceholderResolver.publishedRefreshes() != refreshes) {
                    return;
                }
                propertySources.addAll(sources);
                located.addAll(sources);
                for (PropertySource source : sources) {
                    // a located source read from a file, such as one a locator of the application reads, or an import
                    String location = source.getOrigin().location();
                    if (location.startsWith(ClassPathResourceLoader.PREFIX) || location.startsWith(CLASSPATH_ALL_PREFIX)
                        || location.startsWith(FileSystemResourceLoader.PREFIX)) {
                        recordConfigurationFile(location);
                    }
                }
                if (propertySourcesLocator instanceof BootstrapLocatorMarker bootstrapLocator) {
                    for (String location : bootstrapLocator.getConfigurationFiles()) {
                        recordConfigurationFile(location);
                    }
                    for (PropertySource source : sources) {
                        internalAddPropertySource(source);
                    }
                }
                updateRefreshable(propertySources, registered, located, loadedBefore, preExistingSourceNames);
            }
        }

        OrderUtil.sortOrdered(propertySources);
        // what this read processes from the registry, which an add that waited for it does not process again
        PropertySourcePropertyResolver.RegistrySnapshot registrySnapshot = new PropertySourcePropertyResolver.RegistrySnapshot(snapshotNumber, registered);
        synchronized (propertyPlaceholderResolver.catalogLock()) {
            if (propertyPlaceholderResolver.publishedRefreshes() != refreshes) {
                return;
            }
            propertyPlaceholderResolver.startProcessing(registrySnapshot);
        }
        try {
            for (PropertySource propertySource : propertySources) {
                internalProcessPropertySource(propertySource, refreshes);
            }
            synchronized (propertyPlaceholderResolver.catalogLock()) {
                if (propertyPlaceholderResolver.publishedRefreshes() == refreshes) {
                    configurationFiles = Set.copyOf(locations);
                    readingFiles = ConcurrentHashMap.newKeySet();
                    // not in the finally: a read that fails leaves no processed snapshot, so an add that waited for it processes its property source
                    propertyPlaceholderResolver.finishProcessing(registrySnapshot);
                }
            }
        } finally {
            // what a start has processed is published in one step, also if it fails
            propertyPlaceholderResolver.publishStartCopy();
        }
    }

    /**
     * Keeps which of the property sources of a read are refreshable: only what a read loaded or
     * located itself, which the next refresh drops and loads again. Called with the lock of the
     * catalogs held.
     *
     * @param propertySources        The property sources of the read so far
     * @param registered             Those that the read took from the registry
     * @param located                Those that the locators returned
     * @param loadedBefore           Those that the last read loaded itself
     * @param preExistingSourceNames The names registered when the read began
     */
    private void updateRefreshable(List<PropertySource> propertySources, Set<PropertySource> registered, Set<PropertySource> located,
                                   Set<PropertySource> loadedBefore, Set<String> preExistingSourceNames) {
        refreshablePropertySources.clear();
        for (PropertySource propertySource : propertySources) {
            boolean loaded = !registered.contains(propertySource) || located.contains(propertySource) || loadedBefore.contains(propertySource);
            if (loaded && !PropertySource.CONTEXT.equals(propertySource.getName()) && !preExistingSourceNames.contains(propertySource.getName())) {
                refreshablePropertySources.add(propertySource);
            }
        }
    }

    private void internalAddPropertySource(PropertySource propertySource) {
        propertySources.put(propertySource.getName(), propertySource);
    }

    private void internalProcessPropertySource(PropertySource propertySource, long refreshes) {
        log.debug("Processing property source: {} convention: {}", propertySource.getName(), propertySource.getConvention());
        // within a start into a copy of the published catalogs, which lookups on other threads keep reading until it is published
        propertyPlaceholderResolver.processReadPropertySource(propertySource, propertySource.getConvention(), refreshes);
    }

    /**
     * Resolve the property sources for files passed via system property and system env.
     *
     * @param files The comma separated list of files
     * @return The list of property sources for each file
     */
    private List<PropertySource> readPropertySourceListFromFiles(@Nullable String files) {
        if (files == null || files.isEmpty()) {
            return List.of();
        }
        List<String> list = List.of(files.split(FILE_SEPARATOR));
        if (list.isEmpty()) {
            return List.of();
        }
        getPropertySourceLoaders();
        int order = AbstractPropertySourceLoader.DEFAULT_POSITION + 50;
        List<PropertySource> propertySources = new ArrayList<>(list.size());
        for (String filePath : list) {
            String extension = NameUtils.extension(filePath);
            String fileName = NameUtils.filename(filePath);
            PropertySourceLoader propertySourceLoader = loaderByFormatMap.get(extension);
            if (propertySourceLoader != null) {
                log.debug("Reading property source file {} with loader: {}", filePath, propertySourceLoader);
                PropertySource.Origin sourceOrigin;
                if (filePath.startsWith(ClassPathResourceLoader.PREFIX) || filePath.startsWith(FileSystemResourceLoader.PREFIX)) {
                    sourceOrigin = PropertySource.Origin.of(filePath);
                } else {
                    sourceOrigin = PropertySource.Origin.of(FileSystemResourceLoader.PREFIX + filePath);
                }
                recordConfigurationFile(sourceOrigin.location());
                Optional<Map<String, Object>> properties = readPropertiesFromLoader(fileName, filePath, propertySourceLoader);
                if (properties.isPresent()) {
                    propertySources.add(PropertySource.of(filePath, properties.get(), sourceOrigin, order));
                }
                order++;
            } else {
                throw new ConfigurationException("Unsupported properties file format while reading " + fileName + "." + extension + " from " + filePath);
            }
        }
        return propertySources;
    }

    /**
     * @param name The name to resolver property sources
     * @return The list of property sources
     */
    private List<PropertySource> readPropertySourceList(String name) {
        List<PropertySource> propertySources = new ArrayList<>(configLocations.size());
        for (String configLocation : configLocations) {
            recordConfigurationFiles(configLocation, name);
            ResourceLoader resourceLoader;
            if (configLocation.equals(ClassPathResourceLoader.PREFIX + "/")) {
                resourceLoader = this;
            } else if (configLocation.startsWith(ClassPathResourceLoader.PREFIX)) {
                resourceLoader = this.forBase(configLocation);
            } else  if (configLocation.startsWith(FileSystemResourceLoader.PREFIX)) {
                configLocation = configLocation.substring(FileSystemResourceLoader.PREFIX.length());
                Path configLocationPath = Paths.get(configLocation);
                if (Files.exists(configLocationPath) && Files.isDirectory(configLocationPath) && Files.isReadable(configLocationPath)) {
                    resourceLoader = new DefaultFileSystemResourceLoader(configLocationPath);
                } else {
                    continue; // Skip not existing config location
                }
            } else {
                throw new ConfigurationException("Unsupported config location format: " + configLocation);
            }
            readPropertySourceList(name, resourceLoader, propertySources);
        }
        return propertySources;
    }

    /**
     * Records the files a configuration location is looked in for: the file of the name and of each active
     * environment, in each format a loader reads, whether the location has them or not.
     *
     * @param configLocation The configuration location, such as {@code classpath:/} or {@code file:config/}
     * @param name The name of the files
     */
    private void recordConfigurationFiles(String configLocation, String name) {
        String directory = configLocation.endsWith("/") ? configLocation : configLocation + "/";
        Collection<PropertySourceLoader> propertySourceLoaders = getPropertySourceLoaders();
        if (propertySourceLoaders.isEmpty()) {
            propertySourceLoaders = List.of(new PropertiesPropertySourceLoader());
        }
        Set<String> activeNames = getActiveNames();
        for (PropertySourceLoader propertySourceLoader : propertySourceLoaders) {
            for (String extension : propertySourceLoader.getExtensions()) {
                recordConfigurationFile(directory + name + "." + extension);
                for (String activeName : activeNames) {
                    recordConfigurationFile(directory + name + "-" + activeName + "." + extension);
                }
            }
        }
    }

    private void recordConfigurationFile(String location) {
        readingFiles.add(normalizeConfigurationFile(location));
    }

    /**
     * The form {@link #getConfigurationFiles()} gives a location in: {@code classpath:} and the path of the
     * resource from the root of the class path, or {@code file:} and the absolute path of the file, with forward
     * slashes. A {@code classpath*:} location is a {@code classpath:} one, and a location without either prefix a
     * file, relative to the working directory.
     *
     * @param location The location
     * @return The normalized location
     */
    static String normalizeConfigurationFile(String location) {
        boolean classpath = location.startsWith(ClassPathResourceLoader.PREFIX);
        if (classpath || location.startsWith(CLASSPATH_ALL_PREFIX)) {
            String path = location.substring(classpath ? ClassPathResourceLoader.PREFIX.length() : CLASSPATH_ALL_PREFIX.length());
            try {
                path = Paths.get(path.replace('\\', '/')).normalize().toString();
            } catch (InvalidPathException e) {
                // compared as it is
            }
            path = path.replace('\\', '/');
            int start = 0;
            while (start < path.length() && path.charAt(start) == '/') {
                start++;
            }
            return ClassPathResourceLoader.PREFIX + path.substring(start);
        }
        String file = location.startsWith(FileSystemResourceLoader.PREFIX) ? location.substring(FileSystemResourceLoader.PREFIX.length()) : location;
        try {
            file = Paths.get(file).toAbsolutePath().normalize().toString();
        } catch (InvalidPathException e) {
            // compared as it is
        }
        return FileSystemResourceLoader.PREFIX + file.replace('\\', '/');
    }

    @Override
    public Set<String> getConfigurationFiles() {
        return configurationFiles;
    }

    private void readPropertySourceList(String name, ResourceLoader resourceLoader, List<PropertySource> propertySources) {
        Collection<PropertySourceLoader> propertySourceLoaders = getPropertySourceLoaders();
        if (propertySourceLoaders.isEmpty()) {
            loadPropertySourceFromLoader(name, new PropertiesPropertySourceLoader(logEnabled), propertySources, resourceLoader);
        } else {
            for (PropertySourceLoader propertySourceLoader : propertySourceLoaders) {
                log.debug("Reading property sources from loader: {}", propertySourceLoader);
                loadPropertySourceFromLoader(name, propertySourceLoader, propertySources, resourceLoader);
            }
        }
    }

    /**
     * Adds default property sources.
     *
     * @param propertySources The list of property sources
     */
    private void addDefaultPropertySources(List<PropertySource> propertySources) {
        if (!this.propertySources.containsKey(SystemPropertiesPropertySource.NAME)) {
            propertySources.add(new SystemPropertiesPropertySource());
        }
        if (configuration.isEnvironmentPropertySource() && !this.propertySources.containsKey(EnvironmentPropertySource.NAME)) {
            List<String> includes = configuration.getEnvironmentVariableIncludes();
            List<String> excludes = configuration.getEnvironmentVariableExcludes();
            if (this.names.contains(Environment.KUBERNETES)) {
                propertySources.add(new KubernetesEnvironmentPropertySource(includes, excludes));
            } else {
                propertySources.add(new EnvironmentPropertySource(includes, excludes));
            }
        }
    }

    @Override
    public Optional<PropertyEntry> getPropertyEntry(String name) {
        for (PropertyCatalog propertyCatalog : PropertyCatalog.values()) {
            Map<String, DefaultPropertyEntry> entries = propertyPlaceholderResolver.resolveEntriesForKey(name, false, propertyCatalog);
            if (entries != null) {
                DefaultPropertyEntry entry = entries.get(name);
                if (entry != null) {
                    return Optional.of(entry);
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Obtains the {@link PropertySourceLoader} instances.
     *
     * @return A collection of {@link PropertySourceLoader}
     */
    @Override
    public Collection<PropertySourceLoader> getPropertySourceLoaders() {
        Collection<PropertySourceLoader> currentPropertySourceLoaders = this.propertySourceLoaderList;
        if (currentPropertySourceLoaders == null) {
            synchronized (this) { // double check
                currentPropertySourceLoaders = this.propertySourceLoaderList;
                if (currentPropertySourceLoaders == null) {
                    currentPropertySourceLoaders = evaluatePropertySourceLoaders();
                    this.propertySourceLoaderList = currentPropertySourceLoaders;
                }
            }
        }
        return currentPropertySourceLoaders;
    }

    /**
     * Drops the property source loaders, so that the next read of the property sources creates new
     * instances. The bootstrap context, which refreshes its environment rather than being created
     * again, calls this before each refresh: a loader then sees a refresh as it did when every read
     * of the bootstrap configuration had a new environment, and one that returns its property source
     * only once keeps returning it.
     */
    void resetPropertySourceLoaders() {
        synchronized (this) {
            propertySourceLoaderList = null;
            loaderByFormatMap.clear();
        }
    }

    private Collection<PropertySourceLoader> evaluatePropertySourceLoaders() {
        SoftServiceLoader<PropertySourceLoader> definitions = SoftServiceLoader.load(PropertySourceLoader.class, getClassLoader());
        List<PropertySourceLoader> propertySourceLoaders = definitions.collectAll();
        // created per environment: the loaders log, which a quiet environment must not set up
        List<PropertySourceLoader> builtInLoaders = List.of(
            new YamlPropertySourceLoader(logEnabled),
            new PropertiesPropertySourceLoader(logEnabled),
            new ConstantPropertySourceLoader()
        );
        Collection<PropertySourceLoader> allLoaders = CollectionUtils.concat(builtInLoaders, propertySourceLoaders);
        for (Iterator<PropertySourceLoader> iterator = allLoaders.iterator(); iterator.hasNext(); ) {
            PropertySourceLoader propertySourceLoader = iterator.next();
            if ((!builtInLoaders.contains(propertySourceLoader) && !configuration.isPropertySourceLoaderAllowed(propertySourceLoader)) ||
                !propertySourceLoader.isEnabled()) {
                iterator.remove();
                continue;
            }
            Set<String> extensions = propertySourceLoader.getExtensions();
            for (String extension : extensions) {
                loaderByFormatMap.put(extension, propertySourceLoader);
            }
        }
        return List.copyOf(allLoaders);
    }

    Optional<PropertySource> loadImportedPropertySource(ResourceLoader resourceLoader,
                                                        String resourcePath,
                                                        String sourceName,
                                                        PropertySource.Origin origin) {
        String extension = NameUtils.extension(resourcePath);
        String resourceName = NameUtils.filename(resourcePath);
        if (!extension.isEmpty()) {
            getPropertySourceLoaders();
            PropertySourceLoader propertySourceLoader = loaderByFormatMap.get(extension);
            if (propertySourceLoader == null) {
                throw new ConfigurationException("Unsupported properties file format while reading " + resourceName + " from " + resourcePath);
            }
            return readImportedPropertySource(resourceLoader, resourcePath, sourceName, origin, propertySourceLoader);
        }

        Collection<PropertySourceLoader> loaders = getPropertySourceLoaders();
        if (loaders.isEmpty()) {
            loaders = List.of(new PropertiesPropertySourceLoader(logEnabled));
        }
        for (PropertySourceLoader propertySourceLoader : loaders) {
            Set<String> extensions = propertySourceLoader.getExtensions();
            for (String candidateExtension : extensions) {
                String candidatePath = resourcePath + "." + candidateExtension;
                Optional<PropertySource> imported = readImportedPropertySource(resourceLoader, candidatePath, sourceName, origin, propertySourceLoader);
                if (imported.isPresent()) {
                    return imported;
                }
            }
        }
        return Optional.empty();
    }

    Optional<PropertySource> loadImportedClasspathPropertySource(String resourcePath,
                                                                 String sourceName,
                                                                 PropertySource.Origin origin,
                                                                 boolean allowMultiple) {
        String extension = NameUtils.extension(resourcePath);
        String resourceName = NameUtils.filename(resourcePath);
        if (!extension.isEmpty()) {
            getPropertySourceLoaders();
            PropertySourceLoader propertySourceLoader = loaderByFormatMap.get(extension);
            if (propertySourceLoader == null) {
                throw new ConfigurationException("Unsupported properties file format while reading " + resourceName + " from " + resourcePath);
            }
            return readImportedClasspathPropertySource(resourcePath, sourceName, origin, propertySourceLoader, allowMultiple);
        }

        Collection<PropertySourceLoader> loaders = getPropertySourceLoaders();
        if (loaders.isEmpty()) {
            loaders = List.of(new PropertiesPropertySourceLoader(logEnabled));
        }
        for (PropertySourceLoader propertySourceLoader : loaders) {
            Set<String> extensions = propertySourceLoader.getExtensions();
            for (String candidateExtension : extensions) {
                String candidatePath = resourcePath + "." + candidateExtension;
                Optional<PropertySource> imported = readImportedClasspathPropertySource(candidatePath, sourceName, origin, propertySourceLoader, allowMultiple);
                if (imported.isPresent()) {
                    return imported;
                }
            }
        }
        return Optional.empty();
    }

    Optional<PropertySource> loadImportedPropertySourceFromContent(String content,
                                                                   String sourceName,
                                                                   String extension,
                                                                   PropertySource.Origin origin) {
        getPropertySourceLoaders();
        PropertySourceLoader propertySourceLoader = loaderByFormatMap.get(extension);
        if (propertySourceLoader == null) {
            if (!extension.isEmpty()) {
                throw new ConfigurationException("Unsupported properties content format while reading " + sourceName + "." + extension);
            }
            return Optional.empty();
        }
        try (InputStream in = new ByteArrayInputStream(content.getBytes(StandardCharsets.UTF_8))) {
            Map<String, Object> values = propertySourceLoader.read(sourceName, in);
            if (values.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(PropertySource.of(sourceName, values, origin));
        } catch (IOException e) {
            throw new ConfigurationException("Failed to read properties content for source: " + sourceName + "." + extension, e);
        }
    }

    private Optional<PropertySource> readImportedPropertySource(ResourceLoader resourceLoader,
                                                                String resourcePath,
                                                                String sourceName,
                                                                PropertySource.Origin origin,
                                                                PropertySourceLoader propertySourceLoader) {
        if (resourceLoader instanceof FileSystemResourceLoader) {
            // a file the loader finds is where it is, below the base of the loader if it has one; a file not created
            // yet is where the default loader looks for it
            Optional<URL> resource = resourceLoader.getResource(resourcePath);
            String location = FileSystemResourceLoader.PREFIX + resourcePath;
            if (resource.isPresent()) {
                try {
                    location = FileSystemResourceLoader.PREFIX + Paths.get(resource.get().toURI());
                } catch (URISyntaxException | IllegalArgumentException e) {
                    // the path as given
                }
            }
            recordConfigurationFile(location);
        } else if (resourceLoader == this) {
            recordConfigurationFile(ClassPathResourceLoader.PREFIX + resourcePath);
        }
        try {
            Optional<InputStream> inputStream = resourceLoader.getResourceAsStream(resourcePath);
            if (inputStream.isEmpty()) {
                return Optional.empty();
            }
            try (InputStream in = inputStream.get()) {
                Map<String, Object> values = propertySourceLoader.read(sourceName, in);
                if (values.isEmpty()) {
                    return Optional.empty();
                }
                return Optional.of(PropertySource.of(sourceName, values, origin));
            }
        } catch (IOException e) {
            throw new ConfigurationException("Failed to read imported config: " + resourcePath, e);
        }
    }

    private Optional<PropertySource> readImportedClasspathPropertySource(String resourcePath,
                                                                         String sourceName,
                                                                         PropertySource.Origin origin,
                                                                         PropertySourceLoader propertySourceLoader,
                                                                         boolean allowMultiple) {
        recordConfigurationFile(ClassPathResourceLoader.PREFIX + resourcePath);
        ResourceLoadStrategy strategy = ResourceLoadStrategy.builder()
            .type(allowMultiple ? ResourceLoadStrategyType.MERGE_ALL : ResourceLoadStrategyType.FAIL_ON_DUPLICATE)
            .build();
        List<URL> resources;
        try {
            resources = ClassPathResourceLoader.resolveResources(this, resourcePath, strategy);
        } catch (ResourceDuplicateException e) {
            throw new ConfigurationException(buildDuplicateClasspathImportMessage(resourcePath, e.getResources()));
        } catch (ResourceConflictException e) {
            if (!allowMultiple) {
                throw new ConfigurationException(buildDuplicateClasspathImportMessage(resourcePath, e.getResources()));
            }
            resources = e.getResources();
        }
        if (resources.isEmpty()) {
            return Optional.empty();
        }
        if (!allowMultiple && resources.size() > 1) {
            throw new ConfigurationException(buildDuplicateClasspathImportMessage(resourcePath, resources));
        }
        Map<String, Object> values = new LinkedHashMap<>();
        for (URL resource : resources) {
            try (InputStream in = resource.openStream()) {
                values.putAll(propertySourceLoader.read(sourceName, in));
            } catch (IOException e) {
                throw new ConfigurationException("Failed to read imported config: " + resourcePath, e);
            }
        }
        if (values.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(PropertySource.of(sourceName, values, origin));
    }

    private static String buildDuplicateClasspathImportMessage(String resourcePath, List<URL> resources) {
        StringBuilder message = new StringBuilder("Multiple classpath resources found for import '")
            .append(resourcePath)
            .append("'. Use classpath*:// to load all matches.\nFound:");
        for (URL resource : resources) {
            message.append("\n - ").append(resource.toExternalForm());
        }
        return message.toString();
    }

    private void loadPropertySourceFromLoader(String name, PropertySourceLoader propertySourceLoader, List<PropertySource> propertySources, ResourceLoader resourceLoader) {
        ResourceLoadStrategy strategy = configuration.getConfigurationLoadingStrategy();

        Optional<PropertySource> defaultPropertySource = loadPropertySourceFromLoader(name, propertySourceLoader, resourceLoader, strategy);
        defaultPropertySource.ifPresent(propertySources::add);

        Set<String> activeNames = getActiveNames();
        int i = 0;
        for (String activeName : activeNames) {
            ActiveEnvironment activeEnvironment = ActiveEnvironment.of(activeName, i);
            Optional<PropertySource> propertySource = loadPropertySourceFromLoader(name, propertySourceLoader, resourceLoader, activeEnvironment, strategy);
            propertySource.ifPresent(propertySources::add);
            i++;
        }
    }

    private Optional<PropertySource> loadPropertySourceFromLoader(String name,
                                                                   PropertySourceLoader propertySourceLoader,
                                                                   ResourceLoader resourceLoader,
                                                                   ResourceLoadStrategy strategy) {
        if (propertySourceLoader instanceof AbstractPropertySourceLoader abstractPropertySourceLoader) {
            return loadPropertySourceFromAbstractLoader(name, abstractPropertySourceLoader, resourceLoader, abstractPropertySourceLoader.getOrder(), strategy);
        }
        return propertySourceLoader.load(name, resourceLoader);
    }

    private Optional<PropertySource> loadPropertySourceFromLoader(String name,
                                                                   PropertySourceLoader propertySourceLoader,
                                                                   ResourceLoader resourceLoader,
                                                                   ActiveEnvironment activeEnvironment,
                                                                   ResourceLoadStrategy strategy) {
        if (propertySourceLoader instanceof AbstractPropertySourceLoader abstractPropertySourceLoader) {
            String envName = name + "-" + activeEnvironment.getName();
            int order = abstractPropertySourceLoader.getOrder() + 1 + activeEnvironment.getPriority();
            return loadPropertySourceFromAbstractLoader(envName, abstractPropertySourceLoader, resourceLoader, order, strategy);
        }
        return propertySourceLoader.loadEnv(name, resourceLoader, activeEnvironment);
    }

    private Optional<PropertySource> loadPropertySourceFromAbstractLoader(String fileName,
                                                                          AbstractPropertySourceLoader propertySourceLoader,
                                                                          ResourceLoader resourceLoader,
                                                                          int order,
                                                                          ResourceLoadStrategy strategy) {
        if (!propertySourceLoader.isEnabled()) {
            return Optional.empty();
        }

        final boolean needsAllResources = strategy.type() == ResourceLoadStrategyType.MERGE_ALL
            || strategy.type() == ResourceLoadStrategyType.FAIL_ON_DUPLICATE
            || (strategy.type() == ResourceLoadStrategyType.FIRST_MATCH && strategy.warnOnDuplicates());

        String[] extensions = propertySourceLoader.getExtensions().toArray(new String[0]);
        if (!needsAllResources) {
            // FIRST_MATCH with warnOnDuplicates=false: use first resource without enumerating all
            for (String ext : extensions) {
                String fileExt = fileName + "." + ext;
                Optional<InputStream> config = propertySourceLoader.readInput(resourceLoader, fileExt);
                if (config.isPresent()) {
                    try (InputStream input = config.get()) {
                        Map<String, Object> merged = propertySourceLoader.read(fileName, input);
                        if (!merged.isEmpty()) {
                            return Optional.of(propertySourceLoader.createPropertySource(fileName, merged, order, PropertySource.Origin.of(fileExt)));
                        }
                    } catch (IOException e) {
                        throw new ConfigurationException("I/O exception occurred reading [" + fileExt + "]: " + e.getMessage(), e);
                    }
                }
            }
            return Optional.empty();
        }

        Map<String, List<URL>> extensionResources = new LinkedHashMap<>(extensions.length);
        Set<String> mergeExtensions = new HashSet<>();
        int extensionsWithResources = 0;

        for (String ext : extensions) {
            String fileExt = fileName + "." + ext;
            List<URL> urls;
            try {
                urls = ClassPathResourceLoader.resolveResources(resourceLoader, fileExt, strategy);
            } catch (ResourceDuplicateException e) {
                throw new ConfigurationException(buildDuplicateConfigurationMessage(e.getResourceName(), e.getResources()));
            } catch (ResourceConflictException e) {
                urls = e.getResources();
                mergeExtensions.add(ext);
            }
            extensionResources.put(ext, urls);
            if (!urls.isEmpty()) {
                extensionsWithResources++;
            }
        }

        if (extensionsWithResources > 1 && strategy.type() != ResourceLoadStrategyType.MERGE_ALL) {
            List<URL> allUrls = new ArrayList<>();
            for (List<URL> urls : extensionResources.values()) {
                allUrls.addAll(urls);
            }
            if (!allUrls.isEmpty() && strategy.type() == ResourceLoadStrategyType.FAIL_ON_DUPLICATE) {
                throw new ConfigurationException(buildDuplicateConfigurationMessage(fileName, allUrls));
            }
        }

        for (String ext : extensions) {
            String fileExt = fileName + "." + ext;
            List<URL> urls = Objects.requireNonNullElse(extensionResources.get(ext), Collections.emptyList());
            Map<String, Object> merged = Collections.emptyMap();

            if (urls.isEmpty()) {
                Optional<InputStream> config = propertySourceLoader.readInput(resourceLoader, fileExt);
                if (config.isPresent()) {
                    try (InputStream input = config.get()) {
                        merged = propertySourceLoader.read(fileName, input);
                    } catch (IOException e) {
                        throw new ConfigurationException("I/O exception occurred reading [" + fileExt + "]: " + e.getMessage(), e);
                    }
                }
            } else if (mergeExtensions.contains(ext) && urls.size() > 1) {
                List<URL> orderedUrls = urls;
                if (!strategy.mergeOrder().isEmpty()) {
                    orderedUrls = orderByArtifactPatterns(urls, strategy.mergeOrder());
                }

                if (log.isInfoEnabled()) {
                    log.info("Merging configuration resources '{}' in order: {}", fileExt, orderedUrls);
                }

                Map<String, Object> mergedMap = new LinkedHashMap<>(64);
                for (URL url : orderedUrls) {
                    try (InputStream input = url.openStream()) {
                        mergedMap.putAll(propertySourceLoader.read(fileName, input));
                    } catch (IOException e) {
                        throw new ConfigurationException("I/O exception occurred reading [" + fileExt + "] from [" + url + "]: " + e.getMessage(), e);
                    }
                }
                merged = mergedMap;
            } else {
                Optional<InputStream> config = propertySourceLoader.readInput(resourceLoader, fileExt);
                if (config.isPresent()) {
                    try (InputStream input = config.get()) {
                        merged = propertySourceLoader.read(fileName, input);
                    } catch (IOException e) {
                        throw new ConfigurationException("I/O exception occurred reading [" + fileExt + "]: " + e.getMessage(), e);
                    }
                }
            }

            if (!merged.isEmpty()) {
                return Optional.of(propertySourceLoader.createPropertySource(fileName, merged, order, PropertySource.Origin.of(fileExt)));
            }
        }

        return Optional.empty();
    }

    private static String buildDuplicateConfigurationMessage(String resourceName, List<URL> urls) {
        StringBuilder sb = new StringBuilder(128);
        sb.append("Duplicate configuration resource '").append(resourceName).append("' found on the classpath:");
        for (URL url : urls) {
            sb.append("\n - ").append(url.toExternalForm());
        }
        return sb.toString();
    }

    private static List<URL> orderByArtifactPatterns(List<URL> urls, List<String> artifactPatterns) {
        final List<Pattern> patterns = new ArrayList<>(artifactPatterns.size());
        for (String p : artifactPatterns) {
            try {
                patterns.add(Pattern.compile(p));
            } catch (Exception e) {
                throw new ConfigurationException("Invalid mergeOrder regex pattern: " + p, e);
            }
        }

        record IndexedUrl(int originalIndex, int patternIndex, URL url) {
        }

        List<IndexedUrl> indexed = new ArrayList<>(urls.size());
        for (int i = 0; i < urls.size(); i++) {
            URL url = urls.get(i);
            String artifactName = artifactName(url);
            int index = patterns.size();
            for (int p = 0; p < patterns.size(); p++) {
                if (patterns.get(p).matcher(artifactName).matches()) {
                    index = p;
                    break;
                }
            }
            indexed.add(new IndexedUrl(i, index, url));
        }

        indexed.sort(Comparator
            .comparingInt(IndexedUrl::patternIndex)
            .thenComparingInt(IndexedUrl::originalIndex));

        List<URL> ordered = new ArrayList<>(urls.size());
        for (IndexedUrl idx : indexed) {
            ordered.add(idx.url());
        }
        return ordered;
    }

    private static String artifactName(URL url) {
        String external = url.toExternalForm();

        int bangIndex = external.indexOf("!/");
        String withoutEntry = bangIndex > -1 ? external.substring(0, bangIndex) : external;
        if (withoutEntry.startsWith("jar:")) {
            withoutEntry = withoutEntry.substring(4);
        }
        if (withoutEntry.startsWith(FileSystemResourceLoader.PREFIX)) {
            withoutEntry = withoutEntry.substring(FileSystemResourceLoader.PREFIX.length());
        }

        int slashIndex = withoutEntry.lastIndexOf('/');
        if (slashIndex > -1 && slashIndex < withoutEntry.length() - 1) {
            return withoutEntry.substring(slashIndex + 1);
        }
        return withoutEntry;
    }

    /**
     * Read the property source.
     *
     * @param fileName             Name of the file to be used as property source name
     * @param filePath             Absolute file path
     * @param propertySourceLoader The appropriate property source loader
     * @throws ConfigurationException If unable to find the appropriate property source loader for the given file
     */
    private Optional<Map<String, Object>> readPropertiesFromLoader(String fileName, String filePath, PropertySourceLoader propertySourceLoader) throws ConfigurationException {
        ResourceLoader loader = new ResourceResolver(logEnabled).getSupportingLoader(filePath)
                .orElse(FileSystemResourceLoader.defaultLoader());
        try {
            Optional<InputStream> inputStream = loader.getResourceAsStream(filePath);
            if (inputStream.isPresent()) {
                return Optional.of(propertySourceLoader.read(fileName, inputStream.get()));
            } else {
                throw new ConfigurationException("Failed to read configuration file: " + filePath);
            }
        } catch (IOException e) {
            throw new ConfigurationException("Unsupported properties file: " + fileName);
        }
    }

    @Override
    public void close() {
        // Everything is closed and the environment is stopped even when something fails to close:
        // the first failure is thrown at the end, with the later ones suppressed by it.
        RuntimeException failure = null;
        try {
            propertyPlaceholderResolver.close();
        } catch (Exception e) {
            failure = new RuntimeException("Failed to close property placeholder resolver: " + e.getMessage(), e);
        }
        for (PropertySourcesLocator propertySourcesLocator : propertySourcesLocators) {
            if (propertySourcesLocator instanceof Closeable closeable) {
                try {
                    closeable.close();
                } catch (Exception e) {
                    failure = addFailure(failure, new RuntimeException("Failed to close property sources locator " + propertySourcesLocator.getClass() + ": " + e.getMessage(), e));
                }
            }
        }
        try {
            stop();
        } catch (RuntimeException e) {
            failure = addFailure(failure, e);
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static RuntimeException addFailure(@Nullable RuntimeException failure, RuntimeException next) {
        if (failure == null) {
            return next;
        }
        failure.addSuppressed(next);
        return failure;
    }

    @Override
    public MutableConversionService getConversionService() {
        return mutableConversionService;
    }

    /**
     * The property sources added and removed while a refresh runs, which a refresh that fails
     * applies to the property sources it puts back. They end as if each call had been made on
     * those property sources, in the order the calls were made: a property source that replaces
     * one still registered by its name takes its place, and one added under a name that is not
     * registered goes last. It holds one entry per name.
     */
    private static final class RefreshChanges {
        /**
         * The property sources registered when the refresh started.
         */
        private final Map<String, PropertySource> before;
        /**
         * By name, the property source registered after the last change, {@code null} once it was
         * removed. A name added while it was not registered is moved last, so those names are in
         * the order in which they go last.
         */
        private final Map<String, @Nullable PropertySource> changes = new LinkedHashMap<>();
        /**
         * The names added while they were not registered, which go last rather than where they were.
         */
        private final Set<String> appended = new HashSet<>();

        RefreshChanges(Map<String, PropertySource> before) {
            this.before = before;
        }

        /**
         * Notes a change.
         *
         * @param name   The name of the property source
         * @param source The property source registered by that name, {@code null} when it was removed
         */
        void note(String name, @Nullable PropertySource source) {
            boolean registered = changes.containsKey(name) ? changes.get(name) != null : before.containsKey(name);
            if (source == null) {
                changes.put(name, null);
                appended.remove(name);
            } else if (registered) {
                // takes the place of the property source it replaces
                changes.put(name, source);
            } else {
                // goes last
                changes.remove(name);
                changes.put(name, source);
                appended.add(name);
            }
        }

        /**
         * Applies the changes to the property sources the refresh started with.
         *
         * @param propertySources The property sources, as they were when the refresh started
         */
        void applyTo(Map<String, PropertySource> propertySources) {
            changes.forEach((name, source) -> {
                if (source == null) {
                    propertySources.remove(name);
                } else if (!appended.contains(name)) {
                    propertySources.put(name, source);
                }
            });
            changes.forEach((name, source) -> {
                if (source != null && appended.contains(name)) {
                    propertySources.remove(name);
                    propertySources.put(name, source);
                }
            });
        }
    }
}
