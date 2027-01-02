package io.micronaut.inject.foreach

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.context.env.MapPropertySource
import io.micronaut.context.env.PropertySource
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Issue

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/7919")
class EachPropertyNormalizedNameSpec extends AbstractTypeElementSpec {

    void "an entry configured as #configured is named my-db and binds its properties"() {
        given:
        ApplicationContext context = buildDatabases('NORMALIZED', [
                ("databases.${configured}.url".toString())            : 'the-url',
                ("databases.${configured}.driverClassName".toString()): 'the-driver'
        ])

        when:
        def pool = context.getBean(type(context, 'Pool'), Qualifiers.byName('my-db'))

        then:
        pool.database.name == 'my-db'
        pool.database.url == 'the-url'
        pool.database.driverClassName == 'the-driver'

        cleanup:
        context.close()

        where:
        configured << ['my_db', 'myDb', 'my-db']
    }

    void "a missing bean message for #name points to the normalized name"() {
        given:
        ApplicationContext context = buildDatabases('NORMALIZED', ['databases.my_db.url': 'the-url'])

        when:
        context.getBean(type(context, beanType), Qualifiers.byName(name))

        then:
        NoSuchBeanException e = thrown()
        e.message.contains("Names of configuration entries are converted to kebab case. Use the name [my-db] instead")
        !e.message.contains("Configuration requires entries under the prefix")

        cleanup:
        context.close()

        where:
        name    | beanType
        'my_db' | 'Database'
        'myDb'  | 'Database'
        'my_db' | 'Pool'
    }

    void "a missing bean message points to an entry of a map valued property"() {
        given:
        ApplicationContext context = buildDatabases('NORMALIZED', ['databases': ['my-db': [url: 'the-url']]])

        expect:
        context.getBean(type(context, 'Database'), Qualifiers.byName('my-db')).url == 'the-url'

        when:
        context.getBean(type(context, 'Database'), Qualifiers.byName('my_db'))

        then:
        NoSuchBeanException e = thrown()
        e.message.contains("Use the name [my-db] instead")

        cleanup:
        context.close()
    }

    void "a missing bean message for an entry that isn't configured asks for the entry"() {
        given:
        ApplicationContext context = buildDatabases('NORMALIZED', ['databases.my_db.url': 'the-url'])

        when:
        context.getBean(type(context, 'Database'), Qualifiers.byName('other_db'))

        then:
        NoSuchBeanException e = thrown()
        e.message.contains("Configuration requires entries under the prefix: [databases.other_db]")

        cleanup:
        context.close()
    }

    void "the raw catalog keeps the configured name"() {
        given:
        ApplicationContext context = buildDatabases('RAW', [
                'databases.my_db.url'              : 'the-url',
                'databases.my_db.driver-class-name': 'the-driver',
                'databases.my-other.url'           : 'other-url'
        ])

        when:
        def database = context.getBean(type(context, 'Database'), Qualifiers.byName('my_db'))

        then:
        database.name == 'my_db'
        database.url == 'the-url'
        database.driverClassName == 'the-driver'

        when:
        context.getBean(type(context, 'Database'), Qualifiers.byName('my_other'))

        then:
        NoSuchBeanException e = thrown()
        e.message.contains("Configuration requires entries under the prefix: [databases.my_other]")

        cleanup:
        context.close()
    }

    void "environment variables create entries of the normalized catalog only"() {
        given:
        ApplicationContext context = buildDatabases(catalog, ['databases.one.url': 'the-url'])
        addVariables(context, ['DATABASES_TWO_URL': 'the-url'])

        expect:
        context.getBeansOfType(type(context, 'Database'))*.name.contains('two') == found

        cleanup:
        context.close()

        where:
        catalog      | found
        'NORMALIZED' | true
        'RAW'        | false
    }

    void "the raw catalog binds camel case properties and variables only to kebab case entries like #name"() {
        given:
        ApplicationContext context = buildDatabases('RAW', [
                ("databases.${name}.url".toString())            : 'the-url',
                ("databases.${name}.driverClassName".toString()): 'the-driver'
        ])
        addVariables(context, [(variable): 'variable-url'])

        when:
        def database = context.getBean(type(context, 'Database'), Qualifiers.byName(name))

        then:
        database.url == url
        database.driverClassName == driver

        cleanup:
        context.close()

        where:
        name    | variable              | url            | driver
        'one'   | 'DATABASES_ONE_URL'   | 'variable-url' | 'the-driver'
        'my-db' | 'DATABASES_MY_DB_URL' | 'variable-url' | 'the-driver'
        'my_db' | 'DATABASES_MY_DB_URL' | 'the-url'      | null
    }

    private static void addVariables(ApplicationContext context, Map<String, Object> variables) {
        context.environment.addPropertySource(new MapPropertySource('variables', variables) {
            @Override
            PropertySource.PropertyConvention getConvention() {
                PropertySource.PropertyConvention.ENVIRONMENT_VARIABLE
            }

            @Override
            int getOrder() {
                1000
            }
        })
    }

    private ApplicationContext buildDatabases(String catalog, Map<String, Object> properties) {
        buildContext('test.Database', """
package test;

import io.micronaut.context.annotation.EachBean;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.context.annotation.Parameter;
import io.micronaut.core.value.PropertyCatalog;

@EachProperty(value = "databases", catalog = PropertyCatalog.$catalog)
class Database {
    private final String name;
    private String url;
    private String driverClassName;

    Database(@Parameter String name) {
        this.name = name;
    }

    public String getName() {
        return name;
    }

    public String getUrl() {
        return url;
    }

    public void setUrl(String url) {
        this.url = url;
    }

    public String getDriverClassName() {
        return driverClassName;
    }

    public void setDriverClassName(String driverClassName) {
        this.driverClassName = driverClassName;
    }
}

@EachBean(Database.class)
class Pool {
    private final Database database;

    Pool(Database database) {
        this.database = database;
    }

    public Database getDatabase() {
        return database;
    }
}
""", false, properties)
    }

    private static Class<?> type(ApplicationContext context, String name) {
        context.classLoader.loadClass("test.$name")
    }
}
