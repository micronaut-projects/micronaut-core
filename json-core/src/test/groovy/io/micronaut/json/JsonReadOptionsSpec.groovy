package io.micronaut.json

import io.micronaut.json.JsonReadOptions.CoercionMode
import spock.lang.Specification

class JsonReadOptionsSpec extends Specification {

    void "the default options keep every mapper setting"() {
        expect:
        JsonReadOptions.DEFAULT.maximumNestingDepth() == Integer.MAX_VALUE
        JsonReadOptions.DEFAULT.coercionMode() == CoercionMode.DEFAULT
        !JsonReadOptions.DEFAULT.strictSyntax()
        !JsonReadOptions.DEFAULT.failOnTrailingTokens()
    }

    void "strict options enable every restriction"() {
        when:
        def strict = JsonReadOptions.strict(64)

        then:
        strict.maximumNestingDepth() == 64
        strict.coercionMode() == CoercionMode.STRICT
        strict.strictSyntax()
        strict.failOnTrailingTokens()
    }

    void "each with method changes one option on a copy"() {
        given:
        def base = JsonReadOptions.DEFAULT

        when:
        def depth = base.withMaximumNestingDepth(1)
        def coercion = base.withCoercionMode(CoercionMode.STRICT)
        def syntax = base.withStrictSyntax(true)
        def trailing = base.withFailOnTrailingTokens(true)

        then:
        [depth.maximumNestingDepth(), depth.coercionMode(), depth.strictSyntax(), depth.failOnTrailingTokens()] == [1, CoercionMode.DEFAULT, false, false]
        [coercion.maximumNestingDepth(), coercion.coercionMode(), coercion.strictSyntax(), coercion.failOnTrailingTokens()] == [Integer.MAX_VALUE, CoercionMode.STRICT, false, false]
        [syntax.maximumNestingDepth(), syntax.coercionMode(), syntax.strictSyntax(), syntax.failOnTrailingTokens()] == [Integer.MAX_VALUE, CoercionMode.DEFAULT, true, false]
        [trailing.maximumNestingDepth(), trailing.coercionMode(), trailing.strictSyntax(), trailing.failOnTrailingTokens()] == [Integer.MAX_VALUE, CoercionMode.DEFAULT, false, true]

        and: 'the original is unchanged'
        base.maximumNestingDepth() == Integer.MAX_VALUE
        base.coercionMode() == CoercionMode.DEFAULT
        !base.strictSyntax()
        !base.failOnTrailingTokens()

        and: 'other options survive a later change'
        JsonReadOptions.strict(8).withStrictSyntax(false).maximumNestingDepth() == 8
    }

    void "the nesting depth must be positive"() {
        when:
        JsonReadOptions.DEFAULT.withMaximumNestingDepth(depth)

        then:
        def e = thrown(IllegalArgumentException)
        e.message == 'maximumNestingDepth must be positive'

        when:
        JsonReadOptions.strict(depth)

        then:
        thrown(IllegalArgumentException)

        where:
        depth << [0, -1]
    }

    void "the coercion mode is required"() {
        when:
        JsonReadOptions.DEFAULT.withCoercionMode(null)

        then:
        def e = thrown(NullPointerException)
        e.message == 'coercionMode'
    }

    void "a mapper that does not implement read options rejects them"() {
        when:
        new JsonMapperStreamWriterSpec.WriteValueOnlyMapper().cloneWithReadOptions(JsonReadOptions.strict(8))

        then:
        def e = thrown(UnsupportedOperationException)
        e.message == 'This JSON mapper does not support read options'
    }
}
