package io.micronaut.runtime.beans

import io.micronaut.context.ApplicationContext
import io.micronaut.context.annotation.Mapper
import io.micronaut.core.annotation.Introspected
import io.micronaut.core.convert.ConversionContext
import io.micronaut.core.convert.TypeConverter
import io.micronaut.core.convert.exceptions.ConversionErrorException
import jakarta.inject.Singleton
import spock.lang.AutoCleanup
import spock.lang.Issue
import spock.lang.Shared
import spock.lang.Specification

@Issue("https://github.com/micronaut-projects/micronaut-core/issues/10517")
class MapperCollectionElementsSpec extends Specification {
    @Shared @AutoCleanup ApplicationContext context = ApplicationContext.run()
    @Shared ElementsMapper mapper = context.getBean(ElementsMapper)

    void "elements are converted with a mapper method"() {
        when:
        def result = mapper.toTarget(new ElementsSource(items: [new ItemSource("a"), null, new ItemSource("b")]))

        then:
        result.items.size() == 3
        result.items[0] instanceof ItemTarget
        result.items[0].name == "a"
        result.items[1] == null
        result.items[2] instanceof ItemTarget
    }

    void "elements are converted with a type converter"() {
        when:
        def result = mapper.toTarget(new ElementsSource(numbers: ["1", "2"], converted: [new OtherSource("x")]))

        then:
        result.numbers == [1, 2]
        result.converted[0] instanceof OtherTarget
        result.converted[0].name == "x"
    }

    void "elements of nested collections are converted"() {
        expect:
        mapper.toTarget(new ElementsSource(nested: [["1"], ["2", "3"]])).nested == [[1], [2, 3]]
    }

    void "the collection type is kept"() {
        when:
        def result = mapper.toTarget(new ElementsSource(
            set: new LinkedHashSet<>(["3", "1", "2"]),
            sorted: new TreeSet<>(["10", "9"]),
            deque: new ArrayDeque<>(["1", "2"]),
            arrayList: new ArrayList<>(["1"]),
            copyOnWrite: new java.util.concurrent.CopyOnWriteArrayList<>(["1"])
        ))

        then:
        result.set.toList() == [3, 1, 2]
        result.sorted.toList() == [9, 10]
        result.deque.toList() == [1, 2]
        result.arrayList == [1]
        result.copyOnWrite.toList() == [1]
    }

    void "elements without a converter are kept"() {
        given:
        def list = [new UnmappedSource("a")]

        expect:
        mapper.toTarget(new ElementsSource(unmapped: list)).unmapped.is(list)
    }

    void "a collection with the same element type is not iterated"() {
        given:
        def lazy = new ArrayList<String>() {
            @Override
            Iterator<String> iterator() {
                throw new IllegalStateException("iterated")
            }
        }

        expect:
        mapper.toTarget(new ElementsSource(same: lazy)).same.is(lazy)
        mapper.toTargetRenamed(new ElementsSource(same: lazy)).renamed.is(lazy)
    }

    void "an element that fails to convert is an error"() {
        when:
        mapper.toTarget(new ElementsSource(numbers: ["abc"]))

        then:
        thrown(ConversionErrorException)
    }

    void "elements are not converted with the error strategy"() {
        given:
        def list = ["1"]

        expect:
        mapper.toTargetStrict(new ElementsSource(numbers: list)).numbers.is(list)
    }

    void "elements are converted with explicit mappings"() {
        given:
        def source = new ElementsSource(numbers: ["1"], items: [new ItemSource("a")], amounts: [1.5d])

        when:
        def result = mapper.toTargetExplicit(source)

        then:
        result.renamed == ["1.50"]
        result.numbers == [1]
        result.items[0] instanceof ItemTarget
    }

    void "elements are converted from a nested root and from a map"() {
        expect:
        mapper.fromHolder(new ElementsHolder(new NumbersSource(["1"]))).numbers == [1]
        mapper.fromMap([numbers: ["1"]]).numbers == [1]
        mapper.fromMap([numbers: null]).numbers == null
    }

    void "elements are converted when merging"() {
        when:
        def result = mapper.merge(
            new ElementsSource(numbers: ["1"], set: ["5"] as Set),
            new ElementsSource(numbers: ["2"])
        )

        then:
        result.numbers == [2]
        result.set == [5] as Set
    }
}

@Singleton
abstract class ElementsMapper {
    @Mapper
    abstract ElementsTarget toTarget(ElementsSource source)

    @Mapper
    abstract ItemTarget toItem(ItemSource source)

    @Mapper(conflictStrategy = Mapper.ConflictStrategy.ERROR)
    abstract ElementsTarget toTargetStrict(ElementsSource source)

    @Mapper.Mapping(to = "renamed", from = "same")
    abstract ElementsTarget toTargetRenamed(ElementsSource source)

    @Mapper.Mapping(to = "renamed", from = "amounts", format = "0.00")
    @Mapper.Mapping(to = "numbers", from = "numbers")
    @Mapper.Mapping(to = "items", from = "#{source.items}")
    abstract ElementsTarget toTargetExplicit(ElementsSource source)

    @Mapper.Mapping(from = "source")
    abstract ElementsTarget fromHolder(ElementsHolder holder)

    @Mapper
    abstract ElementsTarget fromMap(Map<String, Object> map)

    @Mapper
    abstract ElementsTarget merge(ElementsSource first, ElementsSource second)
}

@Singleton
class OtherConverter implements TypeConverter<OtherSource, OtherTarget> {
    @Override
    Optional<OtherTarget> convert(OtherSource object, Class<OtherTarget> targetType, ConversionContext context) {
        return Optional.of(new OtherTarget(object.name))
    }
}

@Introspected
class ElementsHolder {
    final NumbersSource source

    ElementsHolder(NumbersSource source) {
        this.source = source
    }
}

@Introspected
class NumbersSource {
    final List<String> numbers

    NumbersSource(List<String> numbers) {
        this.numbers = numbers
    }
}

@Introspected
class ElementsSource {
    List<ItemSource> items
    List<OtherSource> converted
    List<String> numbers
    List<List<String>> nested
    Set<String> set
    SortedSet<String> sorted
    Deque<String> deque
    ArrayList<String> arrayList
    java.util.concurrent.CopyOnWriteArrayList<String> copyOnWrite
    List<UnmappedSource> unmapped
    List<String> same
    List<Double> amounts
}

@Introspected
class ElementsTarget {
    List<ItemTarget> items
    List<OtherTarget> converted
    List<Integer> numbers
    List<List<Integer>> nested
    Set<Integer> set
    SortedSet<Integer> sorted
    Deque<Integer> deque
    ArrayList<Integer> arrayList
    java.util.concurrent.CopyOnWriteArrayList<Integer> copyOnWrite
    List<ItemTarget> unmapped
    List<String> same
    List<String> renamed
}

@Introspected
class ItemSource {
    final String name

    ItemSource(String name) {
        this.name = name
    }
}

@Introspected
class ItemTarget {
    final String name

    ItemTarget(String name) {
        this.name = name
    }
}

@Introspected
class OtherSource {
    final String name

    OtherSource(String name) {
        this.name = name
    }
}

@Introspected
class OtherTarget {
    final String name

    OtherTarget(String name) {
        this.name = name
    }
}

@Introspected
class UnmappedSource {
    final String name

    UnmappedSource(String name) {
        this.name = name
    }
}
