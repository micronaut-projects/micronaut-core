package io.micronaut.inject.foreach

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.ConfigurationReader
import io.micronaut.context.annotation.EachProperty
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Parameter
import io.micronaut.context.annotation.Requires
import io.micronaut.core.value.PropertyCatalog
import io.micronaut.inject.qualifiers.Qualifiers
import spock.lang.Issue
import spock.lang.Specification

class EachPropertyNestedCamelCaseIssue11988Spec extends Specification {

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/11988")
    void "nested camelCase @ConfigurationProperties under @EachProperty(list=true)"() {
        given:
        def context = ApplicationContext.run(
                "foo.bar[0].bloomFilter.expectedSize": '1000',
                "foo.bar[0].bloomFilter.fpp": '0.01'
        )

        when:
        def bean = context.getBean(CamelCaseEachAggregatorConfig, Qualifiers.byName("0"))

        then:
        bean.bloomFilter.expectedSize == 1000
        bean.bloomFilter.fpp == 0.01d

        cleanup:
        context.close()
    }

    void "nested kebab-case @ConfigurationProperties under @EachProperty(list=true)"() {
        given:
        def context = ApplicationContext.run(
                "foo.bar[0].bloom-filter.expectedSize": '1000',
                "foo.bar[0].bloom-filter.fpp": '0.01'
        )

        when:
        def bean = context.getBean(KebabCaseEachAggregatorConfig, Qualifiers.byName("0"))

        then:
        bean.bloomFilter.expectedSize == 1000
        bean.bloomFilter.fpp == 0.01d

        cleanup:
        context.close()
    }

    void "a prefix segment with a capital after a digit is hyphenated like the property key"() {
        given:
        def context = ApplicationContext.run(
                "aws.s3Bar.name": 'flat',
                "foo.bar[0].s3Bar.name": 'nested'
        )

        expect:
        context.getBean(DigitConfig).name == 'flat'
        context.getBean(DigitEachConfig, Qualifiers.byName("0")).s3Bar.name == 'nested'

        cleanup:
        context.close()
    }

    void "a placeholder in a prefix is kept as it is written"() {
        given:
        def context = ApplicationContext.run(
                "CONFIG_ROOT": 'some-root',
                "some-root.green.url": 'placeholder',
                "some-root.clientPools.red.url": 'below',
                "REGION": 'west',
                "some-root.clientPools.west.blue.url": 'between',
                "some-root.2FA.west.orange.url": 'digit',
                "defaultRoot.clientPools.yellow.url": 'default'
        )

        expect:
        context.getBean(PlaceholderConfig, Qualifiers.byName("green")).name == 'green'
        context.getBean(BelowPlaceholderConfig, Qualifiers.byName("red")).name == 'red'
        context.getBean(BetweenPlaceholdersConfig, Qualifiers.byName("blue")).name == 'blue'
        context.getBean(DigitBetweenPlaceholdersConfig, Qualifiers.byName("orange")).name == 'orange'
        context.getBean(DefaultPlaceholderConfig, Qualifiers.byName("yellow")).name == 'yellow'
        prefix(context, BelowPlaceholderConfig) == 'some-root.client-pools.*'

        cleanup:
        context.close()
    }

    void "a camel case prefix is kept for the raw catalog"() {
        given:
        def context = ApplicationContext.run(
                "clientPools.blue.url": 'factory',
                "rawPools.green.maxSize": '5'
        )

        expect:
        context.getBean(RawPool, Qualifiers.byName("blue")).name == 'blue'
        context.getBean(RawConfig, Qualifiers.byName("green")).name == 'green'

        cleanup:
        context.close()
    }

    void "the declared prefix of an enclosing type is kept for the raw catalog"() {
        given:
        def context = ApplicationContext.run(
                "clientPools.size": '3',
                "clientPools.groups.blue.url": 'nested',
                "clientPools.awsRegion.name": 'west',
                "clientPools.awsRegion.groups.blue.url": 'nested',
                "eachPools.red.groups.blue.url": 'nested'
        )

        expect:
        context.getBean(EnclosingConfig).size == 3
        context.getBean(EnclosingConfig.GroupConfig, Qualifiers.byName("blue")).name == 'blue'
        context.getBean(EnclosingConfig.RegionConfig).name == 'west'
        context.getBean(EnclosingConfig.RegionConfig.RegionGroupConfig, Qualifiers.byName("blue")).name == 'blue'

        and: 'below an iterable configuration the path starts with the path of that configuration'
        prefix(context, EnclosingEachConfig) == 'each-pools.*'
        prefix(context, EnclosingEachConfig.GroupConfig) == 'each-pools.*.groups.*'

        cleanup:
        context.close()
    }

    void "different spellings of a raw prefix are different prefixes"() {
        given:
        def context = ApplicationContext.run()

        expect:
        prefix(context, CamelRawConfig) == 'clientPools.*'
        prefix(context, SameRawConfig) == 'clientPools.*'
        prefix(context, KebabRawConfig) == 'clientPools.*.client-pools.*'
        prefix(context, CamelInterface) == 'client-pools'
        prefix(context, MiddleInterface) == 'client-pools.aws-region'
        prefix(context, RawInterface) == 'clientPools.awsRegion.groups.*'

        and: 'but not for the normalized catalog'
        prefix(context, KebabConfig) == 'normal-pools.*'

        cleanup:
        context.close()
    }

    private static String prefix(ApplicationContext context, Class<?> type) {
        context.allBeanDefinitions.find { it.name in [type.name, type.name + '$Intercepted'] }
                .stringValue(ConfigurationReader, ConfigurationReader.PREFIX).get()
    }

    @Requires(property = 'CONFIG_ROOT')
    @EachProperty('${CONFIG_ROOT}')
    static class PlaceholderConfig {
        final String name

        PlaceholderConfig(@Parameter String name) {
            this.name = name
        }
    }

    @Requires(property = 'CONFIG_ROOT')
    @EachProperty('${CONFIG_ROOT}.clientPools')
    static class BelowPlaceholderConfig {
        final String name

        BelowPlaceholderConfig(@Parameter String name) {
            this.name = name
        }
    }

    @Requires(property = 'CONFIG_ROOT')
    @EachProperty('${CONFIG_ROOT}.clientPools.${REGION}')
    static class BetweenPlaceholdersConfig {
        final String name

        BetweenPlaceholdersConfig(@Parameter String name) {
            this.name = name
        }
    }

    @Requires(property = 'CONFIG_ROOT')
    @EachProperty('${CONFIG_ROOT}.2FA.${REGION}')
    static class DigitBetweenPlaceholdersConfig {
        final String name

        DigitBetweenPlaceholdersConfig(@Parameter String name) {
            this.name = name
        }
    }

    @Requires(property = 'CONFIG_ROOT')
    @EachProperty('${missing.root:default-root}.clientPools')
    static class DefaultPlaceholderConfig {
        final String name

        DefaultPlaceholderConfig(@Parameter String name) {
            this.name = name
        }
    }

    @ConfigurationProperties("clientPools")
    static class EnclosingConfig {
        int size

        @ConfigurationProperties("awsRegion")
        static class RegionConfig {
            String name

            @EachProperty(value = "groups", catalog = PropertyCatalog.RAW)
            static class RegionGroupConfig {
                final String name

                RegionGroupConfig(@Parameter String name) {
                    this.name = name
                }
            }
        }

        @EachProperty(value = "groups", catalog = PropertyCatalog.RAW)
        static class GroupConfig {
            final String name

            GroupConfig(@Parameter String name) {
                this.name = name
            }
        }
    }

    @EachProperty("eachPools")
    static class EnclosingEachConfig {

        @EachProperty(value = "groups", catalog = PropertyCatalog.RAW)
        static class GroupConfig {
        }
    }

    @EachProperty(value = "clientPools", catalog = PropertyCatalog.RAW)
    static class CamelRawConfig {
    }

    @EachProperty(value = "clientPools", catalog = PropertyCatalog.RAW)
    static class SameRawConfig extends CamelRawConfig {
    }

    @EachProperty(value = "client-pools", catalog = PropertyCatalog.RAW)
    static class KebabRawConfig extends CamelRawConfig {
    }

    @ConfigurationProperties("clientPools")
    static interface CamelInterface {
    }

    @ConfigurationProperties("awsRegion")
    static interface MiddleInterface extends CamelInterface {
    }

    @EachProperty(value = "groups", catalog = PropertyCatalog.RAW)
    static interface RawInterface extends MiddleInterface {
    }

    @EachProperty("normalPools")
    static class CamelConfig {
    }

    @EachProperty("normal-pools")
    static class KebabConfig extends CamelConfig {
    }

    static class RawPool {
        String name
    }

    @Factory
    static class RawPoolFactory {
        @EachProperty(value = "clientPools", catalog = PropertyCatalog.RAW)
        RawPool pool(@Parameter String name) {
            new RawPool(name: name)
        }
    }

    @EachProperty(value = "rawPools", catalog = PropertyCatalog.RAW)
    static class RawConfig {
        final String name

        RawConfig(@Parameter String name) {
            this.name = name
        }
    }

    @ConfigurationProperties("aws.s3Bar")
    static class DigitConfig {
        String name
    }

    @EachProperty(value = "foo.bar", list = true)
    static interface DigitEachConfig {
        NestedDigitConfig getS3Bar()

        @ConfigurationProperties("s3Bar")
        static interface NestedDigitConfig {
            String getName()
        }
    }

    @EachProperty(value = "foo.bar", list = true)
    static interface CamelCaseEachAggregatorConfig {
        CamelCaseBloomConfig getBloomFilter()

        @ConfigurationProperties("bloomFilter")
        static interface CamelCaseBloomConfig {
            int getExpectedSize()
            double getFpp()
        }
    }

    @EachProperty(value = "foo.bar", list = true)
    static interface KebabCaseEachAggregatorConfig {
        KebabCaseBloomConfig getBloomFilter()

        @ConfigurationProperties("bloom-filter")
        static interface KebabCaseBloomConfig {
            int getExpectedSize()
            double getFpp()
        }
    }
}
