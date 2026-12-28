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
import io.micronaut.context.LifeCycle;
import io.micronaut.core.annotation.Experimental;
import org.jspecify.annotations.Nullable;
import io.micronaut.core.convert.ConversionServiceProvider;
import io.micronaut.core.convert.MutableConversionService;
import io.micronaut.core.io.ResourceLoader;
import io.micronaut.core.io.scan.BeanIntrospectionScanner;
import io.micronaut.core.reflect.ClassUtils;
import io.micronaut.core.util.CollectionUtils;
import io.micronaut.core.util.StringUtils;
import io.micronaut.core.value.PropertyResolver;
import io.micronaut.inject.BeanConfiguration;

import java.lang.annotation.Annotation;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Stream;

/**
 * <p>The current application environment. The environment represents the loaded configuration of the application
 * for a current list of active environment names.</p>
 *
 * <p>The active environment names can be obtained from the {@link #getActiveNames()} method and are established from one
 * of the following sources:
 * </p>
 * <ul>
 *     <li>Environment names passed to the {@link io.micronaut.context.ApplicationContext#run(String...)} method</li>
 *     <li>The value of the {@link #ENVIRONMENTS_PROPERTY} system property</li>
 *     <li>The value of the {@link #ENVIRONMENTS_ENV} environment variable</li>
 *     <li>The class that started the application</li>
 * </ul>
 *
 * <p>When establishing the environment name from the class the started the application Micronaut will inspect the stacktrace. If JUnit or Spock are
 * featured in the stacktrace the {@link #TEST} environment is included. When running from Android the {@link #ANDROID} environment is included.</p>
 *
 * @author Graeme Rocher
 * @since 1.0
 */
public interface Environment extends PropertyResolver, LifeCycle<Environment>, ResourceLoader, ConversionServiceProvider {

    /**
     * Constant for the name micronaut.
     */
    String MICRONAUT = "micronaut";

    /**
     * The test environment.
     */
    String TEST = "test";

    /**
     * The development environment.
     */
    String DEVELOPMENT = "dev";

    /**
     * The android environment.
     */
    String ANDROID = "android";

    /**
     * The cli environment.
     */
    String CLI = "cli";

    /**
     * The cloud environment.
     */
    String CLOUD = "cloud";

    /**
     * The application is executing as a function.
     */
    String FUNCTION = "function";

    /**
     * System property to override the default bootstrap name.
     */
    String BOOTSTRAP_NAME_PROPERTY = "micronaut.bootstrap.name";

    /**
     * Whether the bootstrap context is enabled.
     */
    String BOOTSTRAP_CONTEXT_PROPERTY = "micronaut.bootstrap.context";

    /**
     * The default bootstrap name.
     */
    String CLOUD_PLATFORM_PROPERTY = "micronaut.cloud.platform";

    /**
     * The property that stores additional environments.
     */
    String ENVIRONMENTS_PROPERTY = "micronaut.environments";

    /**
     * The environment key that stores additional environments.
     */
    String ENVIRONMENTS_ENV = "MICRONAUT_ENVIRONMENTS";

    /**
     * The default bootstrap config name.
     */
    String BOOTSTRAP_NAME = "bootstrap";

    /**
     * The default application name.
     */
    String DEFAULT_NAME = "application";

    /**
     * Cloud provider google compute instance.
     */
    String GOOGLE_COMPUTE = "gcp";

    /**
     * Cloud provider for google app engine.
     */
    String GAE = "gae";

    /**
     * Cloud provider amazon ec2.
     */
    String AMAZON_EC2 = "ec2";

    /**
     * Cloud provider Microsoft Azure.
     */
    String AZURE = "azure";

    /**
     * Cloud provider Oracle Cloud.
     */
    String ORACLE_CLOUD = "oraclecloud";

    /**
     * Cloud provider Digital Ocean.
     */
    String DIGITAL_OCEAN = "digitalocean";

    /**
     * Cloud or non cloud provider on bare metal (unknown).
     */
    String BARE_METAL = "baremetal";

    /**
     * Cloud provider IBM cloud.
     */
    String IBM = "ibm";

    /**
     * Running on Kubernetes.
     */
    String KUBERNETES = "k8s";

    /**
     * Running on Cloud Foundry.
     */
    String CLOUD_FOUNDRY = "pcf";

    /**
     * Running on Heroku.
     */
    String HEROKU = "heroku";

    /**
     * The key used to load additional property sources.
     */
    String PROPERTY_SOURCES_KEY = "micronaut.config.files";

    /**
     * The host name environment variable.
     */
    String HOSTNAME = "HOSTNAME";

    /**
     * Property for whether to deduce environments.
     */
    String DEDUCE_ENVIRONMENT_PROPERTY = "micronaut.env.deduction";

    /**
     * Environment key for whether to deduce environments.
     */
    String DEDUCE_ENVIRONMENT_ENV = "MICRONAUT_ENV_DEDUCTION";

    /**
     * Property for whether to deduce cloud environments.
     */
    String DEDUCE_CLOUD_ENVIRONMENT_PROPERTY = "micronaut.env.cloud-deduction";

    /**
     * Environment key for whether to deduce cloud environments.
     */
    String DEDUCE_CLOUD_ENVIRONMENT_ENV = "MICRONAUT_ENV_CLOUD_DEDUCTION";

    /**
     * Creates and returns a new instance of {@link Environment} using the provided
     * application context configuration.
     *
     * @param configuration the application context configuration, must not be null
     * @return a new instance of {@link Environment}, never null
     * @since 5.0
     */
    static Environment create(ApplicationContextConfiguration configuration) {
        return new DefaultEnvironment(configuration);
    }

    /**
     * Should respect the order as provided.
     *
     * @return The active environment names
     */
    Set<String> getActiveNames();

    /**
     * @return The active property sources
     */
    Collection<PropertySource> getPropertySources();

    /**
     * Adds a property source to this environment.
     *
     * @param propertySource The property source
     * @return This environment
     */
    Environment addPropertySource(PropertySource propertySource);

    /**
     * Removes a property source from this environment.
     * @param propertySource The property source
     * @return This environment
     */
    Environment removePropertySource(PropertySource propertySource);

    /**
     * Add an application package. Application packages are candidates for scanning for tools that need it (such as JPA).
     *
     * @param pkg The package to add
     * @return This environment
     */
    Environment addPackage(String pkg);

    /**
     * Exclude configurations by name.
     *
     * @param names The names of the configuration
     * @return This environment
     */
    Environment addConfigurationExcludes(String... names);

    /**
     * Exclude configurations by name.
     *
     * @param names The names of the configuration
     * @return This environment
     */
    Environment addConfigurationIncludes(String... names);

    /**
     * @return The application packages
     */
    Collection<String> getPackages();

    /**
     * @return The placeholder resolver
     */
    PropertyPlaceholderResolver getPlaceholderResolver();

    /**
     * Refresh the environment from the list of {@link PropertySource} instances and return a diff of the changes.
     *
     * <p>One refresh runs at a time. This method and {@link #refresh()} wait up to two seconds for a refresh or a start
     * that another thread runs. If that does not end in time, they return without having read the property sources, and
     * the other thread reads them once more before its refresh ends. Until then lookups give the values from before, and
     * this method returns an empty map. What that later read changes is part of what the next call of this method
     * returns. The same applies, without the wait, to a call made by a property source or a locator that a refresh is
     * reading.</p>
     *
     * @return The properties that changed. One that was changed or removed has the value it had before, {@code null} if
     * that was no value. One that was added has the value it was added with
     */
    Map<String, Object> refreshAndDiff();

    /**
     * Add a property source for the given map.
     *
     * @param name   The name
     * @param values The values
     * @return This environment
     * @deprecated Use {@link #addPropertySource(PropertySource)}
     */
    @Deprecated(forRemoval = true, since = "4.8.0")
    default Environment addPropertySource(String name, @Nullable Map<String, ? super Object> values) {
        if (StringUtils.isNotEmpty(name) && CollectionUtils.isNotEmpty(values)) {
            return addPropertySource(PropertySource.of(name, values));
        }
        return this;
    }

    /**
     * Add an application package. Application packages are candidates for scanning for tools that need it (such as JPA).
     *
     * @param pkg The package to add
     * @return This environment
     */
    default Environment addPackage(Package pkg) {
        addPackage(pkg.getName());
        return this;
    }

    /**
     * Scan the current environment for classes annotated with the given annotation. Use with care, repeated
     * invocations should be avoided for performance reasons.
     *
     * @param annotation The annotation to scan
     * @return The classes
     */
    default Stream<Class<?>> scan(Class<? extends Annotation> annotation) {
        BeanIntrospectionScanner scanner = new BeanIntrospectionScanner();
        return scanner.scan(annotation, getPackages());
    }

    /**
     * Scan the current environment for classes annotated with the given annotation. Use with care, repeated
     * invocations should be avoided for performance reasons.
     *
     * @param annotation The annotation to scan
     * @param packages   The packages to scan
     * @return The classes
     */
    default Stream<Class<?>> scan(Class<? extends Annotation> annotation, String... packages) {
        BeanIntrospectionScanner scanner = new BeanIntrospectionScanner();
        return scanner.scan(annotation, Arrays.asList(packages));
    }

    /**
     * @return The class loader for the environment
     */
    default ClassLoader getClassLoader() {
        return Environment.class.getClassLoader();
    }

    /**
     * Check whether the given class is present within this environment.
     *
     * @param className The class name
     * @return True if it is
     */
    default boolean isPresent(String className) {
        return ClassUtils.isPresent(className, getClassLoader());
    }

    /**
     * Whether the current environment includes the given configuration.
     *
     * @param configuration The configuration
     * @return True if it does
     */
    boolean isActive(BeanConfiguration configuration);

    /**
     * Obtains the {@link PropertySourceLoader} instances.
     *
     * @return A collection of {@link PropertySourceLoader}
     */
    Collection<PropertySourceLoader> getPropertySourceLoaders();

    /**
     * Resolve information about a property.
     *
     * @param name The property name
     * @return The entry.
     * @since 4.8.0
     */
    @Experimental
    default Optional<PropertyEntry> getPropertyEntry(String name) {
        return Optional.empty();
    }

    /**
     * Whether {@link DevelopmentMode development mode} is on: a development launcher sets the
     * {@value DevelopmentMode#PROPERTY} switch to {@code true}, in any case. It is the same test as
     * {@link DevelopmentActive}. It is not the {@value #DEVELOPMENT} environment, a configuration profile any run
     * may activate.
     *
     * <p>A bean meant to be retained across the restarts of development mode must not inject the environment to
     * call this method: the environment is bound to its context, so the context refuses to retain a bean that holds
     * it. Such a bean depends on an optional {@link DevelopmentActive} bean instead.</p>
     *
     * @return True if development mode is on
     * @since 5.3.0
     */
    @Experimental
    default boolean isDevelopmentMode() {
        return DevelopmentMode.isEnabled(this);
    }

    /**
     * The configuration files the environment looked for when it last read its property sources, whether it found
     * them or not: the application and bootstrap files of each configuration location, of each active environment
     * and in each format a {@link PropertySourceLoader} reads, the files {@code micronaut.config.files} names, and
     * the files a {@code micronaut.config.import} imports from the class path or the file system, an optional import
     * of a file that did not exist included. Creating, changing or deleting one of these files changes what a
     * refresh reads.
     *
     * <p>A file is given as {@code classpath:} followed by the path of a resource below the root of the class path,
     * or {@code file:} followed by an absolute path, with forward slashes in both.</p>
     *
     * <p>Only sources read from the class path or the file system are included: a source a
     * {@link PropertySourcesLocator} or a bootstrap locator reads from elsewhere, such as a distributed configuration
     * store (Consul, Kubernetes and the like), names no file, so none is listed for it, and a change there is not
     * seen through these files.</p>
     *
     * @return The files, empty when the environment does not record them
     * @since 5.3.0
     */
    @Experimental
    default Set<String> getConfigurationFiles() {
        return Set.of();
    }

    /**
     * Whether a location names one of the {@link #getConfigurationFiles() configuration files}: a
     * {@code classpath:} or {@code classpath*:} resource path, with or without a leading slash, or a {@code file:}
     * path or a plain file path, which a relative path names from the working directory. The location is
     * normalized to the form {@link #getConfigurationFiles()} uses before it is looked up.
     *
     * @param location The location
     * @return Whether the environment looked for configuration there
     * @since 5.3.0
     */
    @Experimental
    default boolean isConfigurationFile(String location) {
        Set<String> files = getConfigurationFiles();
        return !files.isEmpty() && files.contains(DefaultEnvironment.normalizeConfigurationFile(location));
    }

    /**
     * Retrieves the conversion service instance associated with the environment.
     *
     * @return A {@link io.micronaut.core.convert.ConversionService} that allows adding new type converters.
     * @since 5.0
     */
    @Override
    MutableConversionService getConversionService();
}
