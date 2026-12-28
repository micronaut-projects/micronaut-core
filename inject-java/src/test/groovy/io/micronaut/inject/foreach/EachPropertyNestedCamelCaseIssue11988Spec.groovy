package io.micronaut.inject.foreach

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.EachProperty
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Parameter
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
