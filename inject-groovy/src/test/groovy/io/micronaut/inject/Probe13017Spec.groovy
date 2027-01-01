package io.micronaut.inject
import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
class Probe13017Spec extends AbstractBeanDefinitionSpec {
    void "probe"() {
        given:
        def d = buildBeanDefinition('test.T', '''
package test
import java.lang.annotation.*
import io.micronaut.context.annotation.*
@Retention(RetentionPolicy.RUNTIME) @interface Stereo { String value() default "x" }
enum Level { LOW }
@Retention(RetentionPolicy.RUNTIME) @Target([ElementType.METHOD, ElementType.TYPE_USE])
@interface Tag { String value(); int priority() default 1; Class type() default Object; Level level() default Level.LOW; Stereo nested() default @Stereo("n"); String[] arr() default ["a", "b"]; Stereo[] many() default [@Stereo("q")] }
@jakarta.inject.Singleton class T { @Executable @Tag("from-impl") String place() { "" } }
''')
        def m = d.getRequiredMethod('place')
        println "PROBE 13017 defaults=${m.annotationMetadata.getDefaultValues('test.Tag')}"
        println "PROBE 13017 method=${m.stringValue('test.Tag')} return=${m.returnType.annotationMetadata.stringValue('test.Tag')} returnArg=${m.returnType.asArgument().annotationMetadata.stringValue('test.Tag')}"
        expect: true
    }
}
