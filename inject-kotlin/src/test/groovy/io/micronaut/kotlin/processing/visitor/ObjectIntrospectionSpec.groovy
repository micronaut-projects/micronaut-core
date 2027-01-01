package io.micronaut.kotlin.processing.visitor

import io.micronaut.annotation.processing.test.AbstractKotlinCompilerSpec
import io.micronaut.core.beans.BeanIntrospection
import io.micronaut.core.beans.exceptions.IntrospectionException
import io.micronaut.core.reflect.exception.InstantiationException

class ObjectIntrospectionSpec extends AbstractKotlinCompilerSpec {

    void "test #kind introspection instantiates the singleton"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

@Introspected
$declaration Test {
    fun hello() = "hello"
}
""")
        def singleton = introspection.beanType.getField("INSTANCE").get(null)

        then:
        introspection.instantiate().is(singleton)
        introspection.instantiateInternal(new Object[0]).is(singleton)
        introspection.instantiate(new Object[0]).is(singleton)
        introspection.getConstructorArguments().length == 0

        where:
        kind          | declaration
        "object"      | "object"
        "data object" | "data object"
    }

    void "test the builder of an object without writable properties returns the singleton"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

@Introspected
object Test {
    val name = "a"
}
""")

        expect:
        introspection.isBuildable()
        introspection.builder().build().is(introspection.instantiate())
    }

    void "test an object with a writable property has no builder"() {
        given:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

@Introspected
object Test {
    var name = "a"
}
""")

        when:
        introspection.builder()

        then:
        !introspection.isBuildable()
        thrown(IntrospectionException)
        introspection.instantiate().name == "a"
    }

    void "test nested data object introspection instantiates the singleton"() {
        when:
        def classLoader = buildClassLoader("test.Shape", """
package test

import io.micronaut.core.annotation.Introspected

sealed interface Shape {
    @Introspected
    data object Point : Shape
}
""")
        BeanIntrospection introspection = classLoader.loadClass("test.\$Shape\$Point\$Introspection").newInstance()
        def singleton = introspection.beanType.getField("INSTANCE").get(null)

        then:
        introspection.instantiate().is(singleton)
    }

    void "test companion object is not instantiable"() {
        when:
        def classLoader = buildClassLoader("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

class Test {
    @Introspected
    companion object
}
""")
        BeanIntrospection introspection = classLoader.loadClass("test.\$Test\$Companion\$Introspection").newInstance()
        introspection.instantiate()

        then:
        thrown(InstantiationException)
    }

    void "test object with a static creator instantiates through the creator"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected

@Introspected
object Test {
    @JvmField
    var created = 0

    @JvmStatic
    @Creator
    fun create(): Test {
        created++
        return Test
    }
}
""")
        def singleton = introspection.beanType.getField("INSTANCE").get(null)
        def created = introspection.beanType.getField("created")

        then:
        introspection.instantiate().is(singleton)
        created.getInt(null) == 1
        introspection.instantiateInternal(new Object[0]).is(singleton)
        created.getInt(null) == 2
    }

    void "test object with a static creator and #kind property is buildable: #buildable"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Creator
import io.micronaut.core.annotation.Introspected

@Introspected
object Test {
    $property

    @JvmStatic
    @Creator
    fun create(): Test = Test
}
""")

        then:
        introspection.isBuildable() == buildable

        where:
        kind          | property                   || buildable
        "a writable"  | 'var name: String = "one"' || false
        "a read-only" | 'val name: String = "one"' || true
    }

    void "test object introspection with constructors does not expose the private constructor"() {
        when:
        BeanIntrospection introspection = buildBeanIntrospection("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

@Introspected(constructors = true)
object Test {
    val x = "a"
}
""")
        def singleton = introspection.beanType.getField("INSTANCE").get(null)

        then:
        introspection.instantiate().is(singleton)
        introspection.getConstructors().every { it.arguments.length == 0 && it.instantiate().is(singleton) }
    }

    void "test companion object introspection with constructors does not expose the private constructor"() {
        when:
        def classLoader = buildClassLoader("test.Test", """
package test

import io.micronaut.core.annotation.Introspected

class Test {
    @Introspected(constructors = true)
    companion object
}
""")
        BeanIntrospection introspection = classLoader.loadClass("test.\$Test\$Companion\$Introspection").newInstance()

        then:
        introspection.getConstructor().getTargetConstructor() == null
        introspection.getConstructors().every { it.getTargetConstructor() == null }

        when:
        introspection.getConstructor().instantiate()

        then:
        thrown(InstantiationException)
    }
}
