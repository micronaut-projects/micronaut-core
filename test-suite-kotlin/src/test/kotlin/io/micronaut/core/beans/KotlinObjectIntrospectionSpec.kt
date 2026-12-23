package io.micronaut.core.beans

import io.micronaut.core.annotation.Introspected
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class KotlinObjectIntrospectionSpec {

    // https://github.com/micronaut-projects/micronaut-core/issues/14200
    @Test
    fun introspectionReturnsObjectSingleton() {
        val introspection = BeanIntrospection.getIntrospection(EmptyResult::class.java)

        assertSame(EmptyResult, introspection.instantiate())
    }

    @Test
    fun introspectionReturnsDataObjectSingleton() {
        val introspection = BeanIntrospection.getIntrospection(EndOfStream::class.java)

        assertSame(EndOfStream, introspection.instantiate())
    }
}

@Introspected
object EmptyResult

@Introspected
data object EndOfStream
