package io.micronaut.expressions.util

import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.expressions.EvaluatedExpressionReference
import io.micronaut.inject.annotation.DefaultAnnotationMetadata
import spock.lang.Specification

class EvaluatedExpressionsUtilsSpec extends Specification {

    void "an empty slot of an array of annotation values is skipped while the expressions are collected"() {
        given:
        def expression = new EvaluatedExpressionReference('#{ 1 + 1 }', 'test.Ann', 'value', 'test.$Expr0')
        def nestedExpression = new EvaluatedExpressionReference('#{ 2 }', 'test.Nested', 'value', 'test.$Expr1')
        def nested = new AnnotationValue('test.Nested', [value: nestedExpression] as Map<CharSequence, Object>)
        Map<CharSequence, Object> members = [
                value : expression,
                nested: [nested, null] as AnnotationValue[]
        ]
        def metadata = new DefaultAnnotationMetadata(
                ['test.Ann': members],
                null,
                null,
                ['test.Ann': members],
                null,
                false,
                true
        )

        when:
        def references = EvaluatedExpressionsUtils.findEvaluatedExpressionReferences(metadata)

        then:
        references as Set == [expression, nestedExpression] as Set
    }
}
