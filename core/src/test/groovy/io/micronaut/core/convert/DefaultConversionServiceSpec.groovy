package io.micronaut.core.convert

import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.micronaut.core.convert.exceptions.ConversionErrorException
import io.micronaut.core.type.Argument
import org.slf4j.LoggerFactory
import spock.lang.Specification

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.time.DayOfWeek
import java.util.SequencedCollection
import java.util.SequencedSet
/**
 * Created by graemerocher on 12/06/2017.
 */
class DefaultConversionServiceSpec extends Specification {

    void "test a registrar with a missing optional class is skipped"() {
        given:
        def conversionService = new DefaultMutableConversionService()
        def registrars = [
            new FailingTypeConverterRegistrar(),
            new WorkingTypeConverterRegistrar()
        ]

        when:
        conversionService.registerInternalTypeConverters(registrars)

        then:
        conversionService.convert("123", Integer).get() == 123
        conversionService.convert("registered", TestValue).get() == TestValue.OK
    }

    void "test a registrar with a class that failed to initialize is skipped with a warning"() {
        given:
        def conversionService = new DefaultMutableConversionService()
        Logger logger = (Logger) LoggerFactory.getLogger(DefaultMutableConversionService)
        ListAppender<ILoggingEvent> logged = new ListAppender<>()
        logged.start()
        logger.addAppender(logged)
        def error = new NoClassDefFoundError("Could not initialize class test.Broken")
        error.initCause(new ExceptionInInitializerError("broken"))
        TypeConverterRegistrar registrar = { throw error }

        when:
        conversionService.registerInternalTypeConverters([registrar, new WorkingTypeConverterRegistrar()])

        then:
        conversionService.convert("registered", TestValue).get() == TestValue.OK
        logged.list*.level == [Level.WARN]
        logged.list[0].formattedMessage.contains("failed to initialize")

        cleanup:
        logger.detachAppender(logged)
    }

    void "test other errors of a registrar are not hidden"() {
        given:
        def conversionService = new DefaultMutableConversionService()
        TypeConverterRegistrar registrar = { throw new ExceptionInInitializerError("broken") }

        when:
        conversionService.registerInternalTypeConverters([registrar])

        then:
        thrown(ExceptionInInitializerError)
    }

    void "test default conversion service converts a #sourceObject.class.name to a #targetType.name"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        conversionService.convert(sourceObject, targetType).get() == result

        where:
        sourceObject                            | targetType  | result
        10                                      | Long        | 10L
        10                                      | Float       | 10.0f
        10                                      | String      | "10"
        "1,2"                                   | int[]       | [1, 2] as int[]
        "str"                                   | char[]      | ['s', 't', 'r'] as char[]
        "10"                                    | Byte        | 10
        "10"                                    | Integer     | 10
        "${5 + 5}"                              | Integer     | 10
        "10"                                    | BigInteger  | BigInteger.valueOf(10)
        "yes"                                   | Boolean     | true
        "true"                                  | Boolean     | true
        "Y"                                     | Boolean     | true
        "yes"                                   | boolean     | true
        "on"                                    | boolean     | true
        "off"                                   | boolean     | false
        "false"                                 | boolean     | false
        "n"                                     | boolean     | false
        Boolean.TRUE                            | boolean     | true
        "USD"                                   | Currency    | Currency.getInstance("USD")
        "CET"                                   | TimeZone    | TimeZone.getTimeZone("CET")
        "http://test.com"                       | URL         | new URL("http://test.com")
        "http://test.com"                       | URI         | new URI("http://test.com")
        "monday"                                | DayOfWeek   | DayOfWeek.MONDAY
        ["monday"] as String[]                  | DayOfWeek   | DayOfWeek.MONDAY
        ["monday"] as String[]                  | DayOfWeek[] | [DayOfWeek.MONDAY] as DayOfWeek[]
        "monday,tuesday,monday"                 | Set         | ["monday", "tuesday"] as Set
        "N/A"                                   | Status      | Status.N_OR_A
        ["OK", "N/A"]                           | Status[]    | [Status.OK, Status.N_OR_A]
        "test".getBytes(StandardCharsets.UTF_8) | String      | "test"
    }

    void 'test properties conversion'() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        when:
        def sourceObject = [num: 1, name: 'tim', cool: true]
        def targetType = Properties

        then:
        with(conversionService.convert(sourceObject, targetType).get()) {
            it.size() == 3
            it.num == 1
            it.name == 'tim'
            it.cool == true
        }

        when:
        sourceObject = [1: 1, name: 'tim', cool: true]

        then:
        with(conversionService.convert(sourceObject, targetType).get()) {
            it.size() == 3
            it.containsKey(1)
            it.get(1) == 1
            it.name == 'tim'
            it.cool == true
        }
    }

    void "test empty string conversion"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        !conversionService.convert("", targetType).isPresent()

        where:
        targetType << [File, Date, Integer, BigInteger, Float, Double, Long, Short, Byte, BigDecimal, URL, URI, Locale, UUID, Currency, TimeZone, Charset, Status]
    }

    void "test invalid locale conversion"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        !conversionService.convert("?/", Locale).isPresent()
    }

    void "test invalid locale convert required"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        when:
        conversionService.convertRequired("?/", Locale)

        then:
        def e = thrown(ConversionErrorException)
        e.conversionError.originalValue.get() == "?/"
        e.message.contains('Locale part "?/" contains invalid characters')
    }

    void "test convert required"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        when:
        conversionService.convertRequired("junk", Integer)

        then:
        def e = thrown(ConversionErrorException)
        e.conversionError.originalValue.get() == 'junk'
        e.message == 'Failed to convert argument [integer] for value [junk] due to: For input string: "junk"'
    }

    void "test conversion service with type arguments"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        conversionService.convert(sourceObject, targetType, ConversionContext.of(typeArguments)).get() == result

        where:
        sourceObject | targetType | typeArguments                  | result
        "1,2"        | List       | [E: Argument.of(Integer, 'E')] | [1, 2]
        "1,2"        | Iterable   | [T: Argument.of(Long, 'T')]    | [1l, 2l]
        "1"          | Optional   | [T: Argument.of(Long, 'T')]    | Optional.of(1L)

    }


    void "test sequenced collection conversion service with type arguments"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        when:
        def sequencedSet = conversionService.convert("b,a,b", SequencedSet, ConversionContext.of([E: Argument.of(String, 'E')]))
        def sequencedCollection = conversionService.convert("1,2,3", SequencedCollection, ConversionContext.of([E: Argument.of(Integer, 'E')]))

        then:
        sequencedSet.present
        new ArrayList<>(sequencedSet.get()) == ["b", "a"]
        sequencedCollection.present
        new ArrayList<>(sequencedCollection.get()) == [1, 2, 3]
    }

    void "test conversion service preserves empty string elements for string iterables"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        conversionService.convert(sourceObject, List, ConversionContext.of([E: Argument.of(String, 'E')])).get() == result

        where:
        sourceObject | result
        ""           | [""]
        ","          | ["", ""]
        "a,,b"       | ["a", "", "b"]
    }

    void "test conversion service converts char sequence to string"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()

        expect:
        conversionService.convert(new StringBuilder("value"), String).get() == "value"
        conversionService.convert(new StringBuilder(""), String).get() == ""
    }

    void "test a map conversion drops null values unless the target value is nullable"() {
        given:
        ConversionService conversionService = new DefaultMutableConversionService()
        Map<String, Object> source = new LinkedHashMap<>()
        source.put("present", "1")
        source.put("absent", null)

        when:
        Map objects = conversionService.convert(source, Map, ConversionContext.of([K: Argument.of(String, 'K'), V: Argument.of(Object, 'V')])).get()
        Map integers = conversionService.convert(source, Map, ConversionContext.of([K: Argument.of(String, 'K'), V: Argument.of(Integer, 'V')])).get()
        Map untyped = conversionService.convert(source, Map).get()
        Properties properties = conversionService.convert(source, Properties).get()

        then:
        !objects.containsKey("absent")
        objects.get("present") == "1"
        integers == [present: 1]
        !untyped.containsKey("absent")
        properties == [present: "1"] as Properties
    }

    static final class FailingTypeConverterRegistrar implements TypeConverterRegistrar {
        @Override
        void register(MutableConversionService conversionService) {
            throw new NoClassDefFoundError("org/apache/hc/core5/http/HttpHost")
        }
    }

    static final class WorkingTypeConverterRegistrar implements TypeConverterRegistrar {
        @Override
        void register(MutableConversionService conversionService) {
            conversionService.addConverter(String, TestValue) { value ->
                value == 'registered' ? TestValue.OK : null
            }
        }
    }

    static enum TestValue {
        OK
    }
}
