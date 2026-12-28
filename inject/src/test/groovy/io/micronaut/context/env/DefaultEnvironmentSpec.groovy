/*
 * Copyright 2017-2019 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.context.env

import com.github.stefanbirkner.systemlambda.SystemLambda
import io.micronaut.context.ApplicationContext
import io.micronaut.context.ApplicationContextConfiguration
import io.micronaut.context.exceptions.ConfigurationException
import io.micronaut.core.io.ResourceLoader
import io.micronaut.core.naming.NameUtils
import io.micronaut.core.order.OrderUtil
import io.micronaut.core.util.StringUtils
import spock.lang.Issue
import spock.lang.Specification
import spock.util.environment.RestoreSystemProperties

import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.function.Function

/**
 * Created by graemerocher on 12/06/2017.
 */
@RestoreSystemProperties
class DefaultEnvironmentSpec extends Specification {

    private static final String GOOGLE_APPENGINE_ENVIRONMENT = "GAE_ENV"
    private static final String PCF_ENV = "VCAP_SERVICES"
    private static final String HEROKU_DYNO = "DYNO"
    private static final String K8S_ENV = "KUBERNETES_SERVICE_HOST"

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/13895")
    void "test a refresh after a failed refresh still reads the property sources"() {
        given:
        def fail = new AtomicBoolean(false)
        Throwable readFailure = failure
        def properties = ['testPropKey': 'testPropValue']
        def failing = new PropertySource() {
            @Override
            String getName() { 'failing' }

            @Override
            Object get(String key) { null }

            @Override
            Iterator<String> iterator() {
                if (fail.get()) {
                    throw readFailure
                }
                return Collections.emptyIterator()
            }
        }
        def env = new DefaultEnvironment({['test']})
        env.addPropertySource(failing)
        env.addPropertySource(new MapPropertySource('CustomPS', properties))
        env.start()

        expect:
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValue'

        when: "a refresh fails while it reads the property sources"
        properties.put('testPropKey', 'newValue')
        fail.set(true)
        env.refresh()

        then: "the properties stay as they were"
        def e = thrown(failure.class)
        e.is(failure)
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValue'

        when: "another refresh fails"
        env.refresh()

        then: "the old snapshot is still available and the failure is propagated again"
        def repeated = thrown(failure.class)
        repeated.is(failure)
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValue'

        when: "the next refresh succeeds"
        fail.set(false)
        def changes = env.refreshAndDiff()

        then: "the new value is published and compared with the old snapshot"
        env.getRequiredProperty("testPropKey", String.class) == 'newValue'
        changes['test-prop-key'] == 'testPropValue'

        when: "the environment is refreshed once more"
        changes = env.refreshAndDiff()

        then:
        env.getRequiredProperty("testPropKey", String.class) == 'newValue'
        changes.isEmpty()

        cleanup:
        env.stop()

        where:
        failure << [new IllegalStateException('failed to read the property source'),
                    new AssertionError((Object) 'failed to read the property source')]
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/13895")
    void "test a refresh after a refresh that failed in a property sources locator reads the property sources again"() {
        given:
        File main = File.createTempFile("config-import-failed-refresh", ".properties")
        main.write("app.main=one")
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()
        def previousSources = env.propertySources.toList()

        expect:
        env.getRequiredProperty("app.main", String) == "one"

        when: "a required import is missing, so the config import locator fails the refresh"
        main.write("micronaut.config.import=file://missing.properties\napp.main=one")
        env.refresh()

        then: "the properties stay as they were"
        def e = thrown(ConfigurationException)
        e.message.contains("Required config import not found")
        env.getRequiredProperty("app.main", String) == "one"
        env.propertySources.toList() == previousSources
        !env.containsProperty("micronaut.config.import")

        when: "the file is corrected and changed"
        main.write("app.main=two")
        env.refresh()

        then: "the refresh succeeds and reads the new value"
        env.getRequiredProperty("app.main", String) == "two"

        when: "the corrected source changes again"
        main.write("app.main=three")
        env.refresh()

        then: "the source is still refreshable"
        env.getRequiredProperty("app.main", String) == "three"

        cleanup:
        env?.close()
        System.clearProperty("micronaut.config.files")
        main?.delete()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/13895")
    void "test a refresh after a locator failed with a checked exception reads the property sources again"() {
        given:
        def fail = new AtomicBoolean(false)
        PropertySourcesLocator locator = new PropertySourcesLocator() {
            @Override
            Collection<PropertySource> load(Environment environment) {
                if (fail.get()) {
                    throw new IOException('remote configuration unavailable')
                }
                return []
            }
        }
        def config = new ApplicationContextConfiguration() {
            @Override
            List<String> getEnvironments() { ['test'] }

            @Override
            Collection<PropertySourcesLocator> getPropertySourcesLocators() { [locator] }
        }
        File main = File.createTempFile("locator-checked-failure", ".properties")
        main.write("app.main=one")
        System.setProperty("micronaut.config.files", main.absolutePath)
        def env = new DefaultEnvironment(config).start()

        when:
        main.write("app.main=two")
        fail.set(true)
        env.refresh()

        then:
        thrown(IOException)
        env.getRequiredProperty("app.main", String) == "one"

        when:
        fail.set(false)
        main.write("app.main=three")
        env.refresh()

        then:
        env.getRequiredProperty("app.main", String) == "three"

        cleanup:
        env?.stop()
        System.clearProperty("micronaut.config.files")
        main?.delete()
    }

    void "mapper not reset on refresh"() {
        given:
        Environment environment = new DefaultEnvironment({ ["test"] })
        environment.getConversionService().addConverter(Foo.class, Bar.class, new Function<Foo, Bar>() {
            @Override
            Bar apply(Foo foo) {
                return new Bar(foo.val())
            }
        })
        when:
        environment.start()
        then:
        environment.getConversionService().convert(new Foo("abc"), Bar.class).get().val() == "abc"

        when:
        environment.refresh()
        then:
        environment.getConversionService().convert(new Foo("abc"), Bar.class).get().val() == "abc"
    }

    void "test environment system property resolve"() {
        given:
        System.setProperty("test.foo.bar", "10")
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        expect:
        env.getProperty("test.foo.bar", Integer).get() == 10
        env.getRequiredProperty("test.foo.bar", Integer) == 10
        env.getProperty("test.foo.bar", Integer, 20) == 10
    }

    void "test environment sub property resolve"() {
        given:
        System.setProperty("test.foo.bar", "10")
        System.setProperty("test.bar.foo", "30")
        System.setProperty("test.foo.baz", "20")
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        expect:
        env.getProperty("test.foo", Map.class).get() == [bar: "10", baz: "20"]
    }

    void "test cache related issue when refresh method is executed"() {
        given:
        def propertyMap = ['testPropKey': 'testPropValueOld']
        def propertySource = new MapPropertySource('CustomPS', propertyMap)
        def env = new DefaultEnvironment({['test']})
        env.addPropertySource(propertySource)
        env.start()

        expect:
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValueOld'

        and:
        def testFinished = new AtomicBoolean(false)
        def started = new CountDownLatch(1)
        def executor = Executors.newSingleThreadExecutor()
        def task = executor.submit(new Runnable() {
            @Override
            void run() {
                started.countDown()
                while (!testFinished.get() && !Thread.currentThread().isInterrupted()) {
                    env.getProperty("testPropKey", String.class)
                }
            }
        })
        assert started.await(5, TimeUnit.SECONDS)

        when:
        propertyMap.put('testPropKey', 'testPropValueNew')
        def diff = env.refreshAndDiff()
        testFinished.set(true)

        then:
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValueNew'
        diff.get('test-prop-key') == 'testPropValueOld'

        cleanup:
        testFinished.set(true)
        executor.shutdownNow()
        assert executor.awaitTermination(5, TimeUnit.SECONDS)
        task.get(0, TimeUnit.MILLISECONDS)
    }

    void "test environment refresh and diff"() {
        given:
        System.setProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY, StringUtils.TRUE)
        System.setProperty("micronaut.bootstrap.name", "custom-bootstrap")
        ApplicationContext context = ApplicationContext.builder("test").build()
        context.start()

        when:
        def diff = context.getEnvironment().refreshAndDiff()

        then:
        diff.isEmpty()

        cleanup:
        System.clearProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY)
    }

    void "test environment refresh and diff when bootstrap property changed"() {
        given:
        System.setProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY, StringUtils.TRUE)
        System.setProperty(Environment.ENVIRONMENTS_PROPERTY, "ms")
        Path tempConfigDir = Files.createTempDirectory("micronaut-data-config-")
        Path tempConfigFile = tempConfigDir.resolve("bootstrap-ms.yml")
        tempConfigFile.toFile().text = "prop-key: prop-value-1"

        when:
        ApplicationContext applicationContext = ApplicationContext.builder()
                .overrideConfigLocations("file:" + tempConfigDir)
                .build()
                .start()

        then:
        applicationContext.getRequiredProperty("prop-key", String.class) == "prop-value-1"

        when:
        Files.deleteIfExists(tempConfigFile)
        def diff = applicationContext.getEnvironment().refreshAndDiff()

        then:
        diff.get("prop-key") == "prop-value-1"
        applicationContext.getProperty("prop-key", String.class).isEmpty()

        cleanup:
        if (tempConfigDir) {
            Files.deleteIfExists(tempConfigDir)
        }
        System.clearProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY)
        System.clearProperty(Environment.ENVIRONMENTS_PROPERTY)
    }

    void "test environment system property refresh"() {
        when:
        System.setProperty("test.foo.bar", "10")
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getProperty("test.foo.bar", Integer).get() == 10
        env.getRequiredProperty("test.foo.bar", Integer) == 10
        env.getProperty("test.foo.bar", Integer, 20) == 10

        when:
        System.setProperty("test.foo.bar", "30")
        env = env.refresh()

        then:
        env.getProperty("test.foo.bar", Integer).get() == 30
        env.getRequiredProperty("test.foo.bar", Integer) == 30
        env.getProperty("test.foo.bar", Integer, 20) == 30
    }

    void "test getting environments from a system property"() {
        when:
        System.setProperty(Environment.ENVIRONMENTS_PROPERTY, "foo ,x")
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.activeNames.contains("foo")
        env.activeNames.contains("x")
        //coming from application-foo.yml
        env.getProperty("foo", String).get() == "bar"

        when:
        System.setProperty(Environment.ENVIRONMENTS_PROPERTY, "")
        env = new DefaultEnvironment({ ["test"] }).start()

        then:
        !env.activeNames.contains("foo")
        !env.activeNames.contains("x")
        !env.containsProperty("foo")
    }

    void "test getting environment name from a system property in bootstrap context"() {
        given:
        System.setProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY, StringUtils.TRUE)
        System.setProperty(Environment.ENVIRONMENTS_PROPERTY, "k8s")

        when:
        ApplicationContext applicationContext = ApplicationContext.builder()
                .build()
                .start()

        then:
        applicationContext.getRequiredProperty("test1", String.class) == "test2"

        cleanup:
        applicationContext.stop()
        System.clearProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY)
        System.clearProperty(Environment.ENVIRONMENTS_PROPERTY)
    }

    void "test system property source loader"() {
        given: "a configuration property file is passed from system properties"
        File configPropertiesFile = File.createTempFile("default", ".properties")
        configPropertiesFile.write("foo=bar\n[baz]=bar2")
        System.setProperty("micronaut.config.files", "${configPropertiesFile.absolutePath}")

        when: "load the property sources"
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then: "should be loaded from property source"
        env.getProperty("foo", String).get() == "bar"

        when: "multiple files are passed from system properties"
        File anotherFile = File.createTempFile("config-file", ".properties")
        anotherFile.write("testname=DefaultEnvironmentSpec")
        System.setProperty("micronaut.config.files", "${configPropertiesFile.absolutePath},${anotherFile.absolutePath}")

        and: "load the property sources"
        env.refresh()

        then: "should load values from all files"
        env.getProperty("foo", String).get() == "bar"
        env.getProperty("testname", String).get() == "DefaultEnvironmentSpec"

        when: "propertySource loader does not exists"
        File unsupportedFile = File.createTempFile("unsupported", ".xml")
        anotherFile.write("""
<?xml version="1.0" encoding="UTF-8"?>
<foo>bar</foo>
""")
        System.setProperty("micronaut.config.files", "${unsupportedFile.absolutePath}")

        and: "load the property sources"
        env.refresh()

        then: "should throw exception"
        def e = thrown(ConfigurationException)
        String extension = NameUtils.extension(unsupportedFile.absolutePath);
        String fileName = NameUtils.filename(unsupportedFile.absolutePath);
        e.message == "Unsupported properties file format while reading " + fileName + "." + extension + " from " + unsupportedFile.absolutePath

        when: "file from system property source loader does not override the key"
        System.setProperty("foo.baz", "10")
        configPropertiesFile = File.createTempFile("config-file", ".properties")
        configPropertiesFile.write("foo.baz=50")
        System.setProperty("micronaut.config.files", "${configPropertiesFile.absolutePath}")

        and:
        env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getProperty("foo.baz", Integer).get() == 10

        when: "nothing is passed to micronaut.config.files"
        System.setProperty("micronaut.config.files", "")

        then: "should start normally"
        new DefaultEnvironment({ ["test"] }).start()

        when: "file is is passed as file:path"
        System.clearProperty("foo.baz")
        configPropertiesFile = File.createTempFile("config-file", ".properties")
        configPropertiesFile.write("foo.baz=100")
        System.setProperty("micronaut.config.files", "file:${configPropertiesFile.absolutePath}")

        and:
        env = new DefaultEnvironment({ ["test"] }).start()

        then: "property is set"
        env.getProperty("foo.baz", Integer).get() == 100
    }

    void "test system env source loader"() {
        given: "a configuration property file is passed from system properties"
        File configPropertiesFile = File.createTempFile("default", ".properties")
        configPropertiesFile.write("foo=bar")

        when: "load the property sources"
        Environment env = startEnv(configPropertiesFile.absolutePath)

        then: "should be loaded from property source"
        env.getProperty("foo", String).get() == "bar"

        when: "multiple files are passed from system properties"
        File anotherFile = File.createTempFile("config-file", ".properties")
        anotherFile.write("testname=DefaultEnvironmentSpec")

        and: "load the property sources"
        env = startEnv("${configPropertiesFile.absolutePath},${anotherFile.absolutePath}")

        then: "should load values from all files"
        env.getProperty("foo", String).get() == "bar"
        env.getProperty("testname", String).get() == "DefaultEnvironmentSpec"

        when: "propertySource loader does not exists"
        File unsupportedFile = File.createTempFile("unsupported", ".xml")
        anotherFile.write("""
 <?xml version="1.0" encoding="UTF-8"?>
 <foo>bar</foo>
 """)

        and: "load the property sources"
        startEnv("${unsupportedFile.absolutePath}")

        then: "should throw exception"
        def e = thrown(ConfigurationException)
        String extension = NameUtils.extension(unsupportedFile.absolutePath)
        String fileName = NameUtils.filename(unsupportedFile.absolutePath)
        e.message == "Unsupported properties file format while reading " + fileName + "." + extension + " from " + unsupportedFile.absolutePath

        when: "file from system property source loader does not override the key"
        System.setProperty("foo.baz", "10")
        configPropertiesFile = File.createTempFile("config-file", ".properties")
        configPropertiesFile.write("foo.baz=50")

        and:
        env = startEnv("${configPropertiesFile.absolutePath}")

        then:
        env.getProperty("foo.baz", Integer).get() == 10

        expect: "when nothing is passed to micronaut.config.files then should start normally"
        startEnv("")

        when: "file is is passed as file:path"
        System.clearProperty("foo.baz")
        configPropertiesFile = File.createTempFile("config-file", ".properties")
        configPropertiesFile.write("foo.baz=100")

        and:
        env = startEnv("file:${configPropertiesFile.absolutePath}")

        then: "property is set"
        env.getProperty("foo.baz", Integer).get() == 100

        cleanup:
        System.clearProperty("foo")
        System.clearProperty("foo.bar")
        System.clearProperty("foo.baz")
        System.clearProperty("micronaut.config.files")
    }

    void "test loading property sources from both system and env"() {
        given: "a configuration property file is passed from system properties"
        File configPropertiesFile = File.createTempFile("default", ".properties")
        configPropertiesFile.write("foo.test=bar")

        and: "another file to be passed via env variable"
        File anotherFile = File.createTempFile("default-env", ".properties")
        anotherFile.write("foo.baz=12")

        when: "loading properties sources from both system properties and environment variables"
        System.setProperty("micronaut.config.files", configPropertiesFile.absolutePath)
        Environment env = startEnv(anotherFile.absolutePath)

        then: "properties should be set from both loaders"
        env.getProperty("foo.test", String).get() == "bar"
        env.getProperty("foo.baz", Integer).get() == 12

        when: "files in system properties and env variables have same key"
        configPropertiesFile = File.createTempFile("default-system", ".properties")
        configPropertiesFile.write("foo.baz=100")
        anotherFile = File.createTempFile("default-env", ".properties")
        anotherFile.write("foo.baz=112")

        System.setProperty("micronaut.config.files", configPropertiesFile.absolutePath)
        env = startEnv(anotherFile.absolutePath)

        then:
        env.getProperty("foo.baz", Integer).get() == 112

        cleanup:
        System.clearProperty("foo")
        System.clearProperty("foo.test")
        System.clearProperty("foo.baz")
        System.clearProperty("micronaut.config.files")
    }

    void "test invalid config file location"() {
        when: "loading properties sources from both system properties and environment variables"
        System.setProperty("micronaut.config.files", "/does/not/exist.yaml")
        new DefaultEnvironment({ ["test"] }).start()

        then:
        def ex = thrown(ConfigurationException)
        ex.message == "Failed to read configuration file: /does/not/exist.yaml"
    }

    void "test file config imports support nesting and extensionless probing"() {
        given:
        Path root = Files.createTempDirectory("config-import")
        File main = root.resolve("main.properties").toFile()
        main.write("micronaut.config.import=file://child\napp.main=main")
        File child = root.resolve("child.yml").toFile()
        child.write("""
app:
  child: child
micronaut:
  config:
    import: file://sub/grand.properties
""")
        Path subDir = Files.createDirectories(root.resolve("sub"))
        File grand = subDir.resolve("grand.properties").toFile()
        grand.write("app.grand=grand")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("app.main", String) == "main"
        env.getRequiredProperty("app.child", String) == "child"
        env.getRequiredProperty("app.grand", String) == "grand"

        cleanup:
        System.clearProperty("micronaut.config.files")
        try (def stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
    }

    void "test optional config import does not fail when missing"() {
        given:
        File main = File.createTempFile("config-import-optional", ".properties")
        main.write("micronaut.config.import=optional:file://missing.properties\napp.main=main")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("app.main", String) == "main"

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test required config import still fails after optional miss for same location"() {
        given:
        File main = File.createTempFile("config-import-optional-required", ".properties")
        main.write("micronaut.config.import[0]=optional:file://missing.properties\nmicronaut.config.import[1]=file://missing.properties")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("Required config import not found")

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test required config import fails when missing"() {
        given:
        File main = File.createTempFile("config-import-required", ".properties")
        main.write("micronaut.config.import=file://missing.properties")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("Required config import not found")

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test config import self-import cycle detection"() {
        given:
        File main = File.createTempFile("config-import-self-cycle", ".properties")
        main.write("micronaut.config.import=file://${main.absolutePath}")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("Cycle detected")

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test config import cycle detection"() {
        given:
        Path root = Files.createTempDirectory("config-import-cycle")
        File a = root.resolve("a.properties").toFile()
        a.write("micronaut.config.import=file://b.properties")
        File b = root.resolve("b.properties").toFile()
        b.write("micronaut.config.import=file://a.properties")

        when:
        System.setProperty("micronaut.config.files", a.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        def e = thrown(ConfigurationException)
        e.message.contains("Cycle detected")

        cleanup:
        System.clearProperty("micronaut.config.files")
        try (def stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
    }

    void "test env protocol config import"() {
        given:
        File main = File.createTempFile("config-import-env", ".properties")
        main.write("micronaut.config.import=env://MY_IMPORT_CONFIG.yml")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = SystemLambda.withEnvironmentVariable("MY_IMPORT_CONFIG.yml", "app:\n  from:\n    env: true\n")
            .execute(() -> new DefaultEnvironment({ ["test"] }).start())

        then:
        env.getRequiredProperty("app.from.env", Boolean)

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test classpath protocol config import"() {
        given:
        File main = File.createTempFile("config-import-classpath", ".properties")
        main.write("micronaut.config.import=classpath://config-files.yml")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("config.prop", String) == "config-files.yml"

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
    }

    void "test classpath protocol fails when duplicate import resources are found"() {
        given:
        Path firstRoot = Files.createTempDirectory("config-import-classpath-dup-first")
        Path secondRoot = Files.createTempDirectory("config-import-classpath-dup-second")
        Files.writeString(firstRoot.resolve("duplicate-import.yml"), "app:\n  duplicate: first\n")
        Files.writeString(secondRoot.resolve("duplicate-import.yml"), "app:\n  duplicate: second\n")
        URLClassLoader classLoader = new URLClassLoader([firstRoot.toUri().toURL(), secondRoot.toUri().toURL()] as URL[], this.class.classLoader)
        File main = File.createTempFile("config-import-classpath-dup", ".properties")
        main.write("micronaut.config.import=classpath://duplicate-import.yml")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        def configuration = [
            getEnvironments: { ["test"] },
            getClassLoader : { classLoader }
        ] as ApplicationContextConfiguration
        new DefaultEnvironment(configuration).start()

        then:
        ConfigurationException e = thrown()
        e.message.contains("Use classpath*:// to load all matches")

        cleanup:
        classLoader.close()
        System.clearProperty("micronaut.config.files")
        main.delete()
        try (def stream = Files.walk(firstRoot)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
        try (def stream = Files.walk(secondRoot)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
    }

    void "test classpath wildcard protocol loads duplicate resources in classpath order"() {
        given:
        Path firstRoot = Files.createTempDirectory("config-import-classpath-star-first")
        Path secondRoot = Files.createTempDirectory("config-import-classpath-star-second")
        Files.writeString(firstRoot.resolve("duplicate-import.yml"), "app:\n  first: true\n  value: first\n")
        Files.writeString(secondRoot.resolve("duplicate-import.yml"), "app:\n  second: true\n  value: second\n")
        URLClassLoader classLoader = new URLClassLoader([firstRoot.toUri().toURL(), secondRoot.toUri().toURL()] as URL[], this.class.classLoader)
        File main = File.createTempFile("config-import-classpath-star", ".properties")
        main.write("micronaut.config.import=classpath*://duplicate-import.yml")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        def configuration = [
            getEnvironments: { ["test"] },
            getClassLoader : { classLoader }
        ] as ApplicationContextConfiguration
        Environment env = new DefaultEnvironment(configuration).start()

        then:
        env.getRequiredProperty("app.first", Boolean)
        env.getRequiredProperty("app.second", Boolean)
        env.getRequiredProperty("app.value", String) == "second"

        cleanup:
        classLoader.close()
        System.clearProperty("micronaut.config.files")
        main.delete()
        try (def stream = Files.walk(firstRoot)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
        try (def stream = Files.walk(secondRoot)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
    }

    void "test configtree protocol config import"() {
        given:
        Path root = Files.createTempDirectory("configtree-import")
        Path nested = Files.createDirectories(root.resolve("db"))
        Files.writeString(nested.resolve("password"), "secret")
        File main = File.createTempFile("config-import-configtree", ".properties")
        main.write("micronaut.config.import=configtree://${root.toString()}")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("db.password", String) == "secret"

        cleanup:
        System.clearProperty("micronaut.config.files")
        main.delete()
        try (def stream = Files.walk(root)) {
            stream.sorted(Comparator.reverseOrder())
                .forEach(Files::deleteIfExists)
        }
    }

    def "constructor(String... names) should preserve order specified in micronaut.environments system property"() {
        given: "set environments system property"
        System.setProperty('micronaut.environments', 'cloud, ec2, foo, bar, foo,baz,ec2,cloud,cloud')

        and: "setup environment"
        def env = new DefaultEnvironment({ ["x", "x", "y"] })

        when: "create environment and fetch active env names"
        def envNames = env.getActiveNames().toList()

        then: "env names should be in the same order as defined in micronaut.environment variable, with test env first"
        envNames == ["test", "cloud", "ec2", "foo", "bar", "baz", "x", "y"]
    }

    void "test environments supplied should be a higher priority than deduced and system property"() {
        when:
        def env = new DefaultEnvironment({ [] })

        then:
        env.activeNames.size() == 1
        env.activeNames[0] == "test"

        when:
        env = new DefaultEnvironment({ ["explicit"] })

        then:
        env.activeNames.size() == 2
        env.activeNames[0] == "test"
        env.activeNames[1] == "explicit"

        when:
        System.setProperty("micronaut.environments", "system,property")
        env = new DefaultEnvironment({["explicit"]})

        then:
        env.activeNames.size() == 4
        env.activeNames[0] == "test"
        env.activeNames[1] == "system"
        env.activeNames[2] == "property"
        env.activeNames[3] == "explicit"
    }

    // tag::disableEnvDeduction[]
    void "test disable environment deduction via builder"() {
        when:
        ApplicationContext ctx = ApplicationContext.builder().deduceEnvironment(false).start()

        then:
        !ctx.environment.activeNames.contains(Environment.TEST)

        cleanup:
        ctx.close()
    }
    // end::disableEnvDeduction[]

    void "test disable environment deduction via system property"() {
        when:
        System.setProperty(Environment.CLOUD_PLATFORM_PROPERTY, "GOOGLE_COMPUTE")
        ApplicationContext ctx1 = ApplicationContext.builder().deduceCloudEnvironment(true).build().start()

        then:
        ctx1.environment.activeNames.contains(Environment.GOOGLE_COMPUTE)

        when:
        System.setProperty(Environment.DEDUCE_ENVIRONMENT_PROPERTY, "false")
        ApplicationContext ctx2 = ApplicationContext.run()

        then:
        !ctx2.environment.activeNames.contains(Environment.GOOGLE_COMPUTE)

        cleanup:
        System.setProperty(Environment.DEDUCE_ENVIRONMENT_PROPERTY, "")
        System.setProperty(Environment.CLOUD_PLATFORM_PROPERTY, "")

        ctx1.close()
        ctx2.close()
    }

    void "test add and remove property sources"() {
        given:
        Environment env = new DefaultEnvironment({["test"]}).start()
        PropertySource propertySource = PropertySource.of("test", [foo: 'bar'])

        when:
        env.addPropertySource(propertySource)

        then:
        env.propertySources.contains(propertySource)

        when:
        env.removePropertySource(propertySource)

        then:
        !env.propertySources.contains(propertySource)
    }

    void "test custom property source is not removed after refresh"() {
        ApplicationContext context = ApplicationContext.builder(['static': true]).start()

        expect:
        context.getRequiredProperty("static", Boolean.class)

        when:
        context.getEnvironment().refresh()

        then:
        context.getRequiredProperty("static", Boolean.class)

        cleanup:
        context.close()
    }

    void "test custom property source is not removed after refresh 2"() {
        def env = new DefaultEnvironment({["test"]})
        env.addPropertySource(new MapPropertySource('static', [static: true]))
        env.start()

        expect:
        env.getRequiredProperty("static", Boolean.class)

        when:
        env.refresh()

        then:
        env.getRequiredProperty("static", Boolean.class)

        cleanup:
        env.close()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/13913")
    void "test a property source that reads a random value while the property sources are read gets the value later lookups return: #text"() {
        given:
        def env = new DefaultEnvironment({["test"]})
        env.addPropertySource(PropertySource.of('random', ['app.host': 'localhost', 'app.id': text], 1))
        env.addPropertySource(new PropertySource() {
            @Override
            String getName() { 'derived' }

            @Override
            int getOrder() { 2 }

            @Override
            Object get(String key) {
                key == 'derived.id' ? env.getProperty('app.id', String).orElse(null) : null
            }

            @Override
            Iterator<String> iterator() { ['derived.id'].iterator() }
        })
        env.start()

        expect:
        env.getRequiredProperty('derived.id', String) == env.getRequiredProperty('app.id', String)

        when:
        String started = env.getRequiredProperty('app.id', String)
        env.refresh()

        then: "the refresh draws a new value, the one the property source read"
        env.getRequiredProperty('app.id', String) != started
        env.getRequiredProperty('derived.id', String) == env.getRequiredProperty('app.id', String)

        cleanup:
        env.close()

        where:
        text << ['${random.uuid}', 'http://${app.host}/${random.uuid}']
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/13913")
    void "test a property source added to or removed from a running environment draws new random values"() {
        given:
        def env = new DefaultEnvironment({["test"]})
        env.addPropertySource(PropertySource.of('random', [
                'app.id'  : '${random.uuid}',
                'app.host': 'localhost',
                'app.name': '${app.host}-${random.uuid}',
                'app.ids' : ['${random.uuid}']
        ], 1))
        env.start()
        String started = env.getRequiredProperty('app.id', String)
        String name = env.getRequiredProperty('app.name', String)
        List ids = env.getRequiredProperty('app.ids', List)
        PropertySource unrelated = PropertySource.of('unrelated', ['other.value': 'x'])

        when:
        env.addPropertySource(unrelated)
        String added = env.getRequiredProperty('app.id', String)

        then: "for a text that also names a property, and in a list, too"
        added != started
        env.getRequiredProperty('app.name', String) != name
        env.getRequiredProperty('app.ids', List) != ids

        when:
        env.removePropertySource(unrelated)
        String removed = env.getRequiredProperty('app.id', String)

        then: "the value drawn is the one every later lookup gets"
        removed != added
        env.getRequiredProperty('app.id', String) == removed
        env.getRequiredProperty('app.id', UUID).toString() == removed

        cleanup:
        env.close()
    }

    void "test imported file property source is re-read on refresh"() {
        given:
        File imported = File.createTempFile("config-import-refresh-child", ".properties")
        imported.write("app.imported=one")
        File main = File.createTempFile("config-import-refresh-main", ".properties")
        main.write("micronaut.config.import=file://${imported.absolutePath}\napp.main=main")
        System.setProperty("micronaut.config.files", main.absolutePath)
        ApplicationContext context = ApplicationContext.builder("test").build().start()

        expect:
        context.getRequiredProperty("app.imported", String) == "one"

        when:
        imported.write("app.imported=two")
        def diff = context.getEnvironment().refreshAndDiff()

        then:
        diff.get("app.imported") == "one"
        context.getRequiredProperty("app.imported", String) == "two"

        cleanup:
        context?.close()
        System.clearProperty("micronaut.config.files")
        imported?.delete()
        main?.delete()
    }

    void "test imported file property source change appears in refresh diff changed set"() {
        given:
        File imported = File.createTempFile("config-import-refresh-diff-child", ".properties")
        imported.write("app.imported=before")
        File main = File.createTempFile("config-import-refresh-diff-main", ".properties")
        main.write("micronaut.config.import=file://${imported.absolutePath}\napp.main=main")
        System.setProperty("micronaut.config.files", main.absolutePath)
        ApplicationContext context = ApplicationContext.builder("test").build().start()

        expect:
        context.getRequiredProperty("app.imported", String) == "before"

        when:
        imported.write("app.imported=after")
        Map<String, Object> diff = context.getEnvironment().refreshAndDiff()

        then:
        diff.keySet() == ["app.imported"] as Set
        diff.get("app.imported") == "before"
        context.getRequiredProperty("app.imported", String) == "after"

        cleanup:
        context?.close()
        System.clearProperty("micronaut.config.files")
        imported?.delete()
        main?.delete()
    }

    void "test imported file property source change appears in refresh diff changed set for run configuration"() {
        given:
        File imported = File.createTempFile("config-import-refresh-diff-child", ".properties")
        imported.write("app.imported=before")
        ApplicationContext context = ApplicationContext.run(
                "micronaut.config.import":"file://${imported.absolutePath}",
                "app.main": "main"
        )

        expect:
        context.getRequiredProperty("app.imported", String) == "before"

        when:
        imported.write("app.imported=after")
        Map<String, Object> diff = context.getEnvironment().refreshAndDiff()

        then:
        diff.keySet() == ["app.imported"] as Set
        diff.get("app.imported") == "before"
        context.getRequiredProperty("app.imported", String) == "after"

        cleanup:
        context?.close()
        imported?.delete()
    }

    void "test map config import for file provider"() {
        given:
        File imported = File.createTempFile("config-import-map-child", ".properties")
        imported.write("app.imported=map")
        File main = File.createTempFile("config-import-map-main", ".yml")
        main.write("""micronaut:
  config:
    import:
      provider: file
      resource-path: ${imported.absolutePath}
""")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("app.imported", String) == "map"

        cleanup:
        System.clearProperty("micronaut.config.files")
        env?.close()
        imported?.delete()
        main?.delete()
    }

    void "test list of map config imports for file provider"() {
        given:
        File first = File.createTempFile("config-import-map-list-first", ".properties")
        first.write("app.first=true")
        File second = File.createTempFile("config-import-map-list-second", ".properties")
        second.write("app.second=true")
        File main = File.createTempFile("config-import-map-list-main", ".yml")
        main.write("""micronaut:
  config:
    import:
      - provider: file
        resource-path: ${first.absolutePath}
      - provider: file
        resource-path: ${second.absolutePath}
""")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        Environment env = new DefaultEnvironment({ ["test"] }).start()

        then:
        env.getRequiredProperty("app.first", Boolean)
        env.getRequiredProperty("app.second", Boolean)

        cleanup:
        System.clearProperty("micronaut.config.files")
        env?.close()
        first?.delete()
        second?.delete()
        main?.delete()
    }

    void "test map config import fails when provider is missing"() {
        given:
        File main = File.createTempFile("config-import-map-missing-provider", ".yml")
        main.write("""micronaut:
  config:
    import:
      resource-path: /tmp/demo.properties
""")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        ConfigurationException e = thrown()
        e.message.contains("require non-blank ['provider']")

        cleanup:
        System.clearProperty("micronaut.config.files")
        main?.delete()
    }

    void "test map config import fails when file resource-path is missing"() {
        given:
        File main = File.createTempFile("config-import-map-missing-path", ".yml")
        main.write("""micronaut:
  config:
    import:
      provider: file
""")

        when:
        System.setProperty("micronaut.config.files", main.absolutePath)
        new DefaultEnvironment({ ["test"] }).start()

        then:
        ConfigurationException e = thrown()
        e.message.contains("requires ['resource-path']")

        cleanup:
        System.clearProperty("micronaut.config.files")
        main?.delete()
    }

    void "test property source order"() {
        when:
        System.setProperty("micronaut.config.files", "classpath:config-files.yml,classpath:config-files2.yml")
        System.setProperty("config.prop", "system-property")
        Environment env = SystemLambda.withEnvironmentVariable("CONFIG_PROP", "env-var")
                .execute(() -> {
                    new DefaultEnvironment({["first", "second"]}).start()
                })

        then: "System properties have highest precedence"
        env.getRequiredProperty("config.prop", String.class) == "system-property"

        when:
        System.clearProperty("config.prop")
        env = SystemLambda.withEnvironmentVariable("CONFIG_PROP", "env-var")
                .execute(() -> {
                    new DefaultEnvironment({["first", "second"]}).start()
                })

        then: "Environment variables have next highest precedence"
        env.getRequiredProperty("config.prop", String.class) == "env-var"

        when:
        env = new DefaultEnvironment({["first", "second"]}).start()

        then: "Config files last in the list have precedence over those first in the list"
        env.getRequiredProperty("config.prop", String.class) == "config-files2.yml"

        when:
        System.setProperty("micronaut.config.files", "classpath:config-files.yml")
        env = new DefaultEnvironment({["first", "second"]}).start()

        then: "Config files have precedence over application-*.* files"
        env.getRequiredProperty("config.prop", String.class) == "config-files.yml"

        when:
        System.clearProperty("micronaut.config.files")
        env = new DefaultEnvironment({["first", "second"]}).start()

        then: "Environments last in the list have precedence over those first in the list"
        env.getRequiredProperty("config.prop", String.class) == "application-second.yml"

        when:
        env = new DefaultEnvironment({["first"]}).start()

        then: "Environments files have precedence over normal files"
        env.getRequiredProperty("config.prop", String.class) == "application-first.yml"

        when:
        env = new DefaultEnvironment({[]}).start()

        then: "Normal application files have the least precedence with config folder being last"
        env.getRequiredProperty("config.prop", String.class) == "application.yml"
        env.getRequiredProperty("config-folder-prop", String.class) == "abc"
    }

    void "test custom config locations"() {
        when:
            ApplicationContext applicationContext = ApplicationContext.builder()
                    .overrideConfigLocations("file:./custom-config/", "classpath:custom-config/")
                    .build()
                    .start()

        then: "Normal application files have the least precedence with config folder being last"
            applicationContext.getRequiredProperty("config.prop", String.class) == "file:./custom-config/application.yml"
            applicationContext.getRequiredProperty("custom-config-classpath", String.class) == "xyz"
            applicationContext.getRequiredProperty("custom-config-file", String.class) == "abc"
        cleanup:
            applicationContext.stop()
    }

    void "test custom config locations used in bootstrap environment"() {
        given:
        System.setProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY, StringUtils.TRUE)

        when:
        ApplicationContext applicationContext = ApplicationContext.builder()
                .overrideConfigLocations("file:./custom-config/")
                .build()
                .start()

        List<PropertySource> sources = new ArrayList(applicationContext.getEnvironment().getPropertySources())
        OrderUtil.sort(sources)
        then:
        applicationContext.getRequiredProperty("custom-bootstrap-value", String.class) == "test"
        sources.collect { [it.name, it.order] } == [
                ['application', -300], ['bootstrap', -290], ['env', -190], ['system', -90]
        ]

        cleanup:
        applicationContext.stop()
        System.clearProperty(Environment.BOOTSTRAP_CONTEXT_PROPERTY)
    }

    void "test custom config locations respect environment order"() {
        when:
            ApplicationContext applicationContext = ApplicationContext.builder()
                    .overrideConfigLocations("file:./custom-config/", "classpath:custom-config/")
                    .environments("env1", "env2")
                    .build()
                    .start()

        then: "Environment order establishes property value"
            applicationContext.getRequiredProperty("config.prop", String.class) == "file:./custom-config/application-env2.yml"
            applicationContext.getRequiredProperty("custom-config-classpath", String.class) == "xyz"
            applicationContext.getRequiredProperty("custom-config-file", String.class) == "env2"
        cleanup:
            applicationContext.stop()
    }

    void "test custom config locations respect environment order - reversed"() {
        when:
            ApplicationContext applicationContext = ApplicationContext.builder()
                    .overrideConfigLocations("file:./custom-config/", "classpath:custom-config/")
                    .environments("env2", "env1")
                    .build()
                    .start()

        then: "Environment order establishes property value"
            applicationContext.getRequiredProperty("config.prop", String.class) == "file:./custom-config/application-env1.yml"
            applicationContext.getRequiredProperty("custom-config-classpath", String.class) == "xyz"
            applicationContext.getRequiredProperty("custom-config-file", String.class) == "env1"
        cleanup:
            applicationContext.stop()
    }

    void "test custom config locations - envrionment variables take precedence"() {
        when:
            ApplicationContext applicationContext = SystemLambda.withEnvironmentVariable("CONFIG_PROP", "from-env").execute(() -> {
                ApplicationContext.builder()
                    .overrideConfigLocations("file:./custom-config/", "classpath:custom-config/")
                    .environments("env1", "env2")
                    .build()
                    .start()
            })

        then: "values passed as environment variables take precedence"
            applicationContext.getRequiredProperty("custom-config-classpath", String.class) == "xyz"
            applicationContext.getRequiredProperty("custom-config-file", String.class) == "env2"
            applicationContext.getRequiredProperty("config.prop", String.class) == "from-env"

        cleanup:
            applicationContext.stop()
    }

    void "test custom config locations - system properties take precedence over env"() {
        when:
        ApplicationContext applicationContext = SystemLambda.withEnvironmentVariable("CONFIG_PROP", "from-env").execute(() -> {
                ApplicationContext.builder()
                    .overrideConfigLocations("file:./custom-config/", "classpath:custom-config/")
                    .properties(["config.prop": "from-properties"])
                    .environments("env1", "env2")
                    .build()
                    .start()
            })

        then: "values from properties take precedence"
            applicationContext.getRequiredProperty("custom-config-classpath", String.class) == "xyz"
            applicationContext.getRequiredProperty("custom-config-file", String.class) == "env2"
            applicationContext.getRequiredProperty("config.prop", String.class) == "from-properties"

        cleanup:
            applicationContext.stop()
    }

    void "test specified names have precedence, even if deduced"() {
        when:
        Environment env = new DefaultEnvironment({[]}).start()

        then:
        env.activeNames == ["test"] as Set

        when:
        env = SystemLambda.withEnvironmentVariable("MICRONAUT_ENVIRONMENTS", "first,second,third")
        .execute(() -> {
            new DefaultEnvironment({[]}).start()
        })

        then: // env has priority over deduced
        env.activeNames == ["test", "first", "second", "third"] as Set

        when:
        env = SystemLambda.withEnvironmentVariable("MICRONAUT_ENVIRONMENTS", "first,second,third")
                .execute(() -> {
                    new DefaultEnvironment({["specified"]}).start()
                })

        then: // specified has priority over env
        env.activeNames == ["test", "first", "second", "third", "specified"] as Set

        when:
        env = SystemLambda.withEnvironmentVariable("MICRONAUT_ENVIRONMENTS", "first,second,third")
                .execute(() -> {
                    new DefaultEnvironment({["second"]}).start()
                })

        then: // specified has priority over env, even if already set in env
        env.activeNames == ["test", "first", "third", "second"] as Set
    }

    void "test the default environment is applied"() {
        when: 'environment deduction is on'
        Environment env = new DefaultEnvironment(new ApplicationContextConfiguration() {
            @Override
            List<String> getEnvironments() {
                return Arrays.asList()
            }

            @Override
            List<String> getDefaultEnvironments() {
                return ['default']
            }
        }).start()

        then: 'an environment is deduced so the default is not applied'
        env.activeNames == ['test'] as Set

        when: 'environment deduction is off'
        env = new DefaultEnvironment(new ApplicationContextConfiguration() {
            @Override
            List<String> getEnvironments() {
                return []
            }

            @Override
            List<String> getDefaultEnvironments() {
                return ['default']
            }

            @Override
            Optional<Boolean> getDeduceEnvironments() {
                return Optional.of(false)
            }
        }).start()

        then: 'the default is applied'
        env.activeNames == ['default'] as Set

        when: 'an environment is specified'
        env = new DefaultEnvironment(new ApplicationContextConfiguration() {
            @Override
            List<String> getEnvironments() {
                return ['foo']
            }

            @Override
            List<String> getDefaultEnvironments() {
                return ['default']
            }

            @Override
            Optional<Boolean> getDeduceEnvironments() {
                return Optional.of(false)
            }
        }).start()

        then: 'the default environment is not applied'
        env.activeNames == ['foo'] as Set

        when: 'an environment is specified through env var'
        SystemLambda.withEnvironmentVariable("MICRONAUT_ENVIRONMENTS", "bar")
                .execute(() -> {
                    env = new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList()
                        }

                        @Override
                        List<String> getDefaultEnvironments() {
                            return ['default']
                        }

                        @Override
                        Optional<Boolean> getDeduceEnvironments() {
                            return Optional.of(false)
                        }
                    }).start()
                })

        then: 'the default environment is not applied'
        env.activeNames == ['bar'] as Set

        when: 'an environment is specified through a system prop'
        System.setProperty('micronaut.environments', 'xyz')
        env = new DefaultEnvironment(new ApplicationContextConfiguration() {
            @Override
            List<String> getEnvironments() {
                return Arrays.asList()
            }

            @Override
            List<String> getDefaultEnvironments() {
                return ['default']
            }

            @Override
            Optional<Boolean> getDeduceEnvironments() {
                return Optional.of(false)
            }
        }).start()

        then: 'the default environment is not applied'
        env.activeNames == ['xyz'] as Set
    }

    void "Kubernetes specific variables are excluded by default"() {
        given:
        Environment env = SystemLambda.withEnvironmentVariable("V1_SERVICE_XPTO_SERVICE_HOST", "172.20.232.70")
                .execute {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList(Environment.KUBERNETES)
                        }
                    }).start()
                }

        expect:
        env.propertySources.find {it.name == KubernetesEnvironmentPropertySource.NAME }
        !env.propertySources.find {it.name == EnvironmentPropertySource.NAME }
        !env.getProperty("v1-service-xpto-service-host", String).isPresent()
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/4861")
    void "In the Kubernetes environment, environment variables can be read"() {
        given:
        Environment env = SystemLambda.withEnvironmentVariable("MICRONAUT_SERVER_PORT", "8081")
                .execute {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList(Environment.KUBERNETES)
                        }
                    }).start()
                }

        expect:
        env.getProperty("micronaut.server.port", Integer).get() == 8081
    }
    void "should deduce environment when environment is set to GOOGLE_APPENGINE_ENVIRONMENT"() {

        when: 'an environment is specified through env var as GOOGLE_APPENGINE_ENVIRONMENT '
        Environment env = SystemLambda.withEnvironmentVariable(GOOGLE_APPENGINE_ENVIRONMENT, "standard")
                .execute(() -> {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList()
                        }

                        @Override
                        List<String> getDefaultEnvironments() {
                            return ['default']
                        }

                        @Override
                        Optional<Boolean> getDeduceEnvironments() {
                            return Optional.of(true)
                        }
                    }).start()
                })

        then: 'the environment is deduced'
        env.activeNames == ["test", Environment.GAE, Environment.GOOGLE_COMPUTE, Environment.CLOUD] as Set
    }

    void "should deduce environment when environment is set to PCF_ENV"() {

        when: 'an environment is specified through env var as PCF_ENV '
        Environment env = SystemLambda.withEnvironmentVariable(PCF_ENV, "{}")
                .execute(() -> {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList()
                        }

                        @Override
                        List<String> getDefaultEnvironments() {
                            return ['default']
                        }

                        @Override
                        Optional<Boolean> getDeduceEnvironments() {
                            return Optional.of(true)
                        }
                    }).start()
                })

        then: 'the environment is deduced'
        env.activeNames == ["test", Environment.CLOUD_FOUNDRY, Environment.CLOUD] as Set
    }

    void "should deduce environment when environment is set to HEROKU_DYNO"() {

        when: 'an environment is specified through env var as HEROKU_DYNO '
        Environment env = SystemLambda.withEnvironmentVariable(HEROKU_DYNO, "web.1")
                .execute(() -> {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList()
                        }

                        @Override
                        List<String> getDefaultEnvironments() {
                            return ['default']
                        }

                        @Override
                        Optional<Boolean> getDeduceEnvironments() {
                            return Optional.of(true)
                        }
                    }).start()
                })

        then: 'the environment is deduced'
        env.activeNames == ["test", Environment.HEROKU, Environment.CLOUD] as Set
    }
    void "should deduce environment when environment is set to K8S_ENV"() {

        when: 'an environment is specified through env var as K8S_ENV '
        Environment env = SystemLambda.withEnvironmentVariable(K8S_ENV, "x.x.x.x")
                .execute(() -> {
                    new DefaultEnvironment(new ApplicationContextConfiguration() {
                        @Override
                        List<String> getEnvironments() {
                            return Arrays.asList()
                        }

                        @Override
                        List<String> getDefaultEnvironments() {
                            return ['default']
                        }

                        @Override
                        Optional<Boolean> getDeduceEnvironments() {
                            return Optional.of(true)
                        }
                    }).start()
                })

        then: 'the environment is deduced'
        env.activeNames == ["test", Environment.KUBERNETES, Environment.CLOUD] as Set
    }

    static record Foo(String val) {}

    static record Bar(String val) {}

    private static Environment startEnv(String files) {
        return SystemLambda.withEnvironmentVariable(StringUtils.convertDotToUnderscore(Environment.PROPERTY_SOURCES_KEY), files)
                .execute(() -> {
                    new DefaultEnvironment({ ["test"] }).start()
                })
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/12941")
    void "test property value is never null when refresh method is executed"() {
        given:
        def propertyMap = ['testPropKey': 'testPropValueOld']
        def propertySource = new MapPropertySource('CustomPS', propertyMap)
        def env = new DefaultEnvironment({['test']})
        env.addPropertySource(propertySource)
        env.start()

        def testFinished = new AtomicBoolean(false)
        def oldValueObserved = new CountDownLatch(1)
        def newValueObserved = new CountDownLatch(1)
        Set<String> observedValues = Collections.synchronizedSet(new HashSet<>())
        def executor = Executors.newSingleThreadExecutor()
        def task = executor.submit(new Runnable() {
            @Override
            void run() {
                while (!testFinished.get() && !Thread.currentThread().isInterrupted()) {
                    String value = env.getProperty("testPropKey", String.class).orElse(null)
                    observedValues.add(value)
                    if (value == 'testPropValueOld') {
                        oldValueObserved.countDown()
                    } else if (value == 'testPropValueNew') {
                        newValueObserved.countDown()
                    }
                }
            }
        })
        assert oldValueObserved.await(5, TimeUnit.SECONDS)

        when:
        propertyMap.put('testPropKey', 'testPropValueNew')
        def diff = env.refreshAndDiff()
        assert newValueObserved.await(5, TimeUnit.SECONDS)
        testFinished.set(true)
        executor.shutdown()

        then:
        assert executor.awaitTermination(5, TimeUnit.SECONDS)
        env.getRequiredProperty("testPropKey", String.class) == 'testPropValueNew'
        diff.get('test-prop-key') == 'testPropValueOld'
        observedValues.containsAll(['testPropValueOld', 'testPropValueNew'])
        !observedValues.contains(null)

        cleanup:
        testFinished.set(true)
        executor.shutdownNow()
        assert executor.awaitTermination(5, TimeUnit.SECONDS)
        task.get(0, TimeUnit.MILLISECONDS)
        env.stop()
    }

    void "test property source loader filter: #scenario"() {
        given:
        Path root = Files.createTempDirectory("property-source-loader-filter")
        Path services = root.resolve("META-INF/services/" + PropertySourceLoader.name)
        Files.createDirectories(services.parent)
        Files.writeString(services, loaderType.name + "\n")
        Files.writeString(root.resolve("application.yml"), "loader-filter.yaml: from-yaml\n")
        Files.writeString(root.resolve("application.properties"), "loader-filter.properties=from-properties\n")
        def classLoader = new URLClassLoader([root.toUri().toURL()] as URL[], DefaultEnvironmentSpec.classLoader)
        def locations = ["file:" + root.toString()]
        def configuration = allowed == null
                ? new LoaderFilterConfiguration(classLoader, locations)
                : new FilteredLoaderConfiguration(classLoader, locations, allowed, !expected)

        when:
        Environment env = Environment.create(configuration)
        env.start()

        then:
        env.getProperty("loader-filter.custom", String).orElse(null) == (expected ? "from-custom" : null)
        env.getRequiredProperty("loader-filter.yaml", String) == "from-yaml"
        env.getRequiredProperty("loader-filter.properties", String) == "from-properties"

        cleanup:
        env?.close()
        classLoader?.close()
        root?.toFile()?.deleteDir()

        where:
        scenario                         | allowed | loaderType               || expected
        "default allows the loader"      | null    | FilterTestLoader         || true
        "filter allows the loader"       | true    | FilterTestLoader         || true
        "filter rejects the loader"      | false   | FilterTestLoader         || false
        "accepted loader disables itself" | true   | DisabledFilterTestLoader || false
    }

    private static class LoaderFilterConfiguration implements ApplicationContextConfiguration {
        final ClassLoader classLoader
        final List<String> overrideConfigLocations

        LoaderFilterConfiguration(ClassLoader classLoader, List<String> overrideConfigLocations) {
            this.classLoader = classLoader
            this.overrideConfigLocations = overrideConfigLocations
        }

        @Override
        List<String> getEnvironments() {
            []
        }
    }

    private static class FilteredLoaderConfiguration extends LoaderFilterConfiguration {
        private final boolean allowDiscoveredLoaders
        private final boolean failIfCalled

        FilteredLoaderConfiguration(ClassLoader classLoader, List<String> locations, boolean allowDiscoveredLoaders, boolean failIfCalled) {
            super(classLoader, locations)
            this.allowDiscoveredLoaders = allowDiscoveredLoaders
            this.failIfCalled = failIfCalled
        }

        @Override
        boolean isPropertySourceLoaderAllowed(PropertySourceLoader loader) {
            if (loader instanceof FilterTestLoader) {
                loader.failIfCalled = failIfCalled
            }
            allowDiscoveredLoaders
        }
    }

    static class FilterTestLoader implements PropertySourceLoader {
        boolean failIfCalled

        @Override
        Optional<PropertySource> load(String resourceName, ResourceLoader resourceLoader) {
            assert !failIfCalled : "A rejected or disabled loader must not run"
            Optional.of(PropertySource.of("loader-filter", ["loader-filter.custom": "from-custom"]))
        }

        @Override
        Optional<PropertySource> loadEnv(String resourceName, ResourceLoader resourceLoader, ActiveEnvironment activeEnvironment) {
            assert !failIfCalled : "A rejected or disabled loader must not run"
            Optional.empty()
        }

        @Override
        Map<String, Object> read(String name, InputStream input) {
            [:]
        }
    }

    static class DisabledFilterTestLoader extends FilterTestLoader {
        @Override
        boolean isEnabled() {
            false
        }
    }
}
