package io.micronaut.inject.foreach

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.annotation.ConfigurationReader

class ConfigurationPrefixSpec extends AbstractTypeElementSpec {

    void "the prefix #prefix is calculated as #expected"() {
        given:
        def definition = buildBeanDefinition('test.TestConfig', """
package test;

import io.micronaut.context.annotation.EachProperty;

@EachProperty("$prefix")
class TestConfig {
}
""")

        expect:
        definition.stringValue(ConfigurationReader, ConfigurationReader.PREFIX).get() == expected

        where:
        prefix                                | expected
        'clientPools'                         | 'client-pools.*'
        'aws.s3Bar'                           | 'aws.s3-bar.*'
        '${ROOT}'                             | '${ROOT}.*'
        'clientPools.my${ROOT}'               | 'client-pools.my${ROOT}.*'
        '${ROOT}.clientPools'                 | '${ROOT}.client-pools.*'
        '${ROOT}.clientPools.${REGION}'       | '${ROOT}.client-pools.${REGION}.*'
        '${ROOT}.2FA.${REGION}'               | '${ROOT}.2-fa.${REGION}.*'
        '${ROOT:someRoot.child}.clientPools'  | '${ROOT:someRoot.child}.client-pools.*'
        '${A:${B:someRoot.child}}.awsRegion'  | '${A:${B:someRoot.child}}.aws-region.*'
    }

    void "the prefix of #type is calculated as #expected for the raw catalog"() {
        given:
        def definition = buildBeanDefinition("test.$type", """
package test;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.annotation.EachProperty;
import io.micronaut.core.value.PropertyCatalog;

@ConfigurationProperties("clientPools")
class Outer {
    @EachProperty(value = "myGroups", catalog = PropertyCatalog.RAW)
    static class RawInner {
    }

    @EachProperty("myGroups")
    static class Inner {
    }
}

@EachProperty(value = "clientPools", catalog = PropertyCatalog.RAW)
class RawParent {
}

@EachProperty(value = "clientPools", catalog = PropertyCatalog.RAW)
class SameChild extends RawParent {
}

@EachProperty(value = "client-pools", catalog = PropertyCatalog.RAW)
class OtherChild extends RawParent {
}

@EachProperty("clientPools")
class Parent {
}

@EachProperty("client-pools")
class Child extends Parent {
}
""")

        expect:
        definition.stringValue(ConfigurationReader, ConfigurationReader.PREFIX).get() == expected

        where:
        type             | expected
        'Outer$RawInner' | 'clientPools.myGroups.*'
        'Outer$Inner'    | 'client-pools.my-groups.*'
        'SameChild'      | 'clientPools.*'
        'OtherChild'     | 'clientPools.*.client-pools.*'
        'Child'          | 'client-pools.*'
    }
}
