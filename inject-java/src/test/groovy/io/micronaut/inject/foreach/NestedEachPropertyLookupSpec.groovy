package io.micronaut.inject.foreach

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.ConfigurationProperties
import io.micronaut.context.annotation.EachBean
import io.micronaut.context.annotation.EachProperty
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Parameter
import io.micronaut.context.annotation.Replaces
import io.micronaut.context.annotation.Requires
import io.micronaut.context.exceptions.NoSuchBeanException
import io.micronaut.core.value.PropertyCatalog
import io.micronaut.inject.qualifiers.Qualifiers
import jakarta.inject.Named
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Specification

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/11550")
class NestedEachPropertyLookupSpec extends Specification {

    static final String SPEC = 'NestedEachPropertyLookupSpec'

    @AutoCleanup
    ApplicationContext context = ApplicationContext.run(
            'spec.name': SPEC,
            'config.outers.outer-a.inners.inner-a.value': 'aa',
            'config.outers.outer-a.inners.inner-b.value': 'ab',
            'config.outers.outer-a.inners.inner-b.detail.text': 'ab-detail',
            'config.outers.outer-b.inners.inner-a.value': 'ba',
            'config.outers.outer-b.inners.inner-a.leaves.leaf.value': 'ba-leaf',
            'config.outers.outer-c.other': 'no inners',
            'listed.root.outers[0].inners[0].value': '00',
            'listed.root.outers[0].inners[1].value': '01',
            'listed.root.outers[1].inners[0].value': '10',
            'mixed.x.middle.items[0].value': 'x0',
            'mixed.x.middle.items[1].value': 'x1',
            'mixed.y.middle.items[0].value': 'y0',
            'typed.outers.a.inners.x.value': 'ax',
            'typed.outers.b.inners.x.value': 'bx',
            'plain.outers.a.inners.x.value': 'plain-ax',
            'raw.outers.NorthWest.inners.x.value': 'raw-x',
            'raw.outers.NorthWest.inners.x.subs.Deep.value': 'raw-deep',
            'raw.outers.SouthEast.inners.InnerEast.value': 'raw-inner-east',
            'replaced.outers.a.inners.x.value': 'replaced',
            'made.outers.a.inners.x.value': 'made-ax',
            'off.outers.a.inners.b.value': 'disabled'
    )

    void "nested @EachProperty beans are found without their parent"() {
        when:
        def inners = context.getBeansOfType(Outer.Inner)

        then:
        inners.collect { [it.name, it.value] } as Set == [['inner-a', 'aa'], ['inner-b', 'ab'], ['inner-a', 'ba']] as Set
        inners.size() == 3
        context.getBean(Outer.Inner, Qualifiers.byName('outer-a-inner-b')).value == 'ab'
        context.getBean(Outer.Inner, Qualifiers.byName('outer-b-inner-a')).value == 'ba'
        !context.findBean(Outer.Inner, Qualifiers.byName('outer-b-inner-b')).present

        and: "the parents get the same beans afterwards"
        def outerA = context.getBean(Outer, Qualifiers.byName('outer-a'))
        outerA.inners*.value as Set == ['aa', 'ab'] as Set
        outerA.inners.every { inners.any { inner -> inner.is(it) } }
        context.getBean(Outer, Qualifiers.byName('outer-b')).inners*.value == ['ba']
        !context.getBean(Outer, Qualifiers.byName('outer-c')).inners
    }

    void "nested @EachProperty beans are found after their parent"() {
        when:
        context.getBeansOfType(Outer)

        then:
        context.getBeansOfType(Outer.Inner)*.value as Set == ['aa', 'ab', 'ba'] as Set
    }

    void "@EachBean of a nested @EachProperty"() {
        expect:
        context.getBeansOfType(InnerBean)*.inner*.value as Set == ['aa', 'ab', 'ba'] as Set
        context.getBean(InnerBean, Qualifiers.byName('outer-a-inner-a')).inner.value == 'aa'
        context.getBean(InnerBean, Qualifiers.byName('outer-b-inner-a')).inner.value == 'ba'
    }

    void "configuration nested in a nested @EachProperty"() {
        expect:
        context.getBeansOfType(Outer.Inner.Leaf)*.value == ['ba-leaf']
        context.getBean(Outer.Inner.Leaf, Qualifiers.byName('outer-b-inner-a-leaf')).value == 'ba-leaf'
        context.getBeansOfType(Outer.Inner.Detail)*.text == ['ab-detail']
    }

    void "nested @EachProperty lists"() {
        expect:
        context.getBeansOfType(ListOuter.ListInner).collect { [it.index, it.value] } as Set == [[0, '00'], [1, '01'], [0, '10']] as Set
        context.getBean(ListOuter.ListInner, Qualifiers.byName('1-0')).value == '10'
        context.getBeansOfType(Mixed.Middle.Item)*.value as Set == ['x0', 'x1', 'y0'] as Set
        context.getBean(Mixed.Middle.Item, Qualifiers.byName('x-1')).value == 'x1'
    }

    void "nested @EachProperty within @ConfigurationProperties"() {
        expect:
        context.getBean(Plain.PlainOuter.PlainInner, Qualifiers.byName('a-x')).value == 'plain-ax'
    }

    void "nested @EachProperty within a parent that uses the raw catalog"() {
        expect:
        context.getBean(RawOuter.RawInner, Qualifiers.byName('NorthWest-x')).value == 'raw-x'
        context.getBean(RawOuter.RawInner, Qualifiers.byName('SouthEast-inner-east')).value == 'raw-inner-east'
        context.getBeansOfType(RawOuter.RawInner)*.value as Set == ['raw-x', 'raw-inner-east'] as Set
        context.getBean(RawOuter.RawInner.RawSub, Qualifiers.byName('NorthWest-x-Deep')).value == 'raw-deep'
        context.getBean(RawOuter, Qualifiers.byName('NorthWest')).inners*.value == ['raw-x']
        context.getBean(RawOuter, Qualifiers.byName('SouthEast')).inners*.value == ['raw-inner-east']
    }

    void "nested @EachProperty whose parent type is also made by a factory"() {
        expect:
        context.getBean(MadeOuter.MadeInner, Qualifiers.byName('a-x')).value == 'made-ax'
    }

    void "no beans when a factory replaces the parent"() {
        expect:
        context.getBeansOfType(ReplacedOuter)*.name == ['replacement']
        context.getBeansOfType(ReplacedOuter.ReplacedInner).empty
    }

    void "nested @EachProperty interfaces"() {
        expect:
        context.getBeansOfType(InterfaceOuter.InterfaceInner)*.value as Set == ['ax', 'bx'] as Set
        context.getBean(InterfaceOuter.InterfaceInner, Qualifiers.byName('b-x')).value == 'bx'
    }

    void "no beans when the parent is disabled"() {
        expect:
        context.getBeansOfType(DisabledOuter.DisabledInner).empty

        when:
        context.getBean(DisabledOuter.DisabledInner)

        then:
        thrown(NoSuchBeanException)
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty('config.outers')
    static class Outer {
        final String name
        List<Inner> inners

        Outer(@Parameter String name) {
            this.name = name
        }

        @EachProperty('inners')
        static class Inner {
            final String name
            String value

            Inner(@Parameter String name) {
                this.name = name
            }

            @ConfigurationProperties('detail')
            static class Detail {
                String text
            }

            @EachProperty('leaves')
            static class Leaf {
                String value
            }
        }
    }

    // a second candidate for the enclosing type
    @Requires(property = 'spec.name', value = SPEC)
    @Singleton
    @Named('special')
    static class SpecialOuter extends Outer {
        SpecialOuter() {
            super('special')
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachBean(Outer.Inner)
    static class InnerBean {
        final Outer.Inner inner

        InnerBean(@Parameter Outer.Inner inner) {
            this.inner = inner
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty(value = 'listed.root.outers', list = true)
    static class ListOuter {

        @EachProperty(value = 'inners', list = true)
        static class ListInner {
            final Integer index
            String value

            ListInner(@Parameter Integer index) {
                this.index = index
            }
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty('mixed')
    static class Mixed {

        @ConfigurationProperties('middle')
        static class Middle {

            @EachProperty(value = 'items', list = true)
            static class Item {
                String value
            }
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty('typed.outers')
    static interface InterfaceOuter {

        @EachProperty('inners')
        static interface InterfaceInner {
            String getValue()
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty(value = 'raw.outers', catalog = PropertyCatalog.RAW)
    static class RawOuter {
        List<RawInner> inners

        @EachProperty('inners')
        static class RawInner {
            String value

            @EachProperty(value = 'subs', catalog = PropertyCatalog.RAW)
            static class RawSub {
                String value
            }
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty('made.outers')
    static class MadeOuter {
        final String name

        MadeOuter(@Parameter String name) {
            this.name = name
        }

        @EachProperty('inners')
        static class MadeInner {
            String value
        }
    }

    // the configuration and not one of these beans encloses MadeInner
    @Requires(property = 'spec.name', value = SPEC)
    @Factory
    static class MadeOuterFactory {

        @Singleton
        @Named('made-1')
        MadeOuter first() {
            new MadeOuter('factory')
        }

        @Singleton
        @Named('made-2')
        MadeOuter second() {
            new MadeOuter('factory')
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @EachProperty('replaced.outers')
    static class ReplacedOuter {
        final String name

        ReplacedOuter(@Parameter String name) {
            this.name = name
        }

        @EachProperty('inners')
        static class ReplacedInner {
            String value
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @Factory
    static class ReplacedOuterFactory {

        @Singleton
        @Replaces(ReplacedOuter)
        ReplacedOuter replacement() {
            new ReplacedOuter('replacement')
        }
    }

    @Requires(property = 'spec.name', value = SPEC)
    @ConfigurationProperties('plain')
    static class Plain {

        @EachProperty('outers')
        static class PlainOuter {

            @EachProperty('inners')
            static class PlainInner {
                String value
            }
        }
    }

    @Requires(property = 'spec.name', value = 'other')
    @EachProperty('off.outers')
    static class DisabledOuter {

        @EachProperty('inners')
        static class DisabledInner {
            String value
        }
    }
}
