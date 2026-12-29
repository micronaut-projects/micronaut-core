package io.micronaut.inject.beanimport

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaFileObjects
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.beanimport.fixtures.PrivateInjectConstructorBean
import io.micronaut.inject.writer.BeanDefinitionWriter
import io.smallrye.faulttolerance.CircuitBreakerMaintenanceImpl
import io.smallrye.faulttolerance.DefaultAsyncExecutorProvider
import io.smallrye.faulttolerance.DefaultExistingCircuitBreakerNames
import io.smallrye.faulttolerance.DefaultFallbackHandlerProvider
import io.smallrye.faulttolerance.DefaultFaultToleranceOperationProvider
import io.smallrye.faulttolerance.ExecutorHolder
import jakarta.inject.Named
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import spock.lang.Issue

import javax.tools.JavaFileObject
import java.nio.charset.StandardCharsets

class BeanImportSpec extends AbstractTypeElementSpec {

    void "test bean import with primitive array constructor"() {
        given:
        ApplicationContext context = buildContext('''
package beanimporttest1;

import io.micronaut.context.annotation.*;
import jakarta.inject.Named;
import java.nio.charset.StandardCharsets;

@Import(classes=io.micronaut.inject.beanimport.UpstreamByteConstructorBean.class)
class Application {}

@Factory
class BytesFactory {
    @Bean
    @Named("some-bytes")
    byte[] myBytes() {
        return "test".getBytes(StandardCharsets.UTF_8);
    }
}
''')
        def bean = context.getBean(UpstreamByteConstructorBean)

        expect:
        bean.toString() == 'test'
    }

    @Issue("https://github.com/micronaut-projects/micronaut-core/issues/10262")
    void "test an import into #importingPackage sets the fields #direct of #bean directly"() {
        given:
        JavaFiles files = importOfBeanWithFields(importingPackage, bean)

        when:
        Set<String> assigned = []
        int reflective = 0
        definitionClass(files).accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            MethodVisitor visitMethod(int access, String name, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9) {
                    @Override
                    void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                        if (opcode == Opcodes.PUTFIELD) {
                            assigned << field
                        }
                    }

                    @Override
                    void visitMethodInsn(int opcode, String owner, String method, String methodDescriptor, boolean isInterface) {
                        if (method == 'setFieldWithReflection') {
                            reflective++
                        }
                    }
                }
            }
        }, 0)

        then:
        assigned == direct as Set
        reflective == 4 - direct.size()

        when:
        ApplicationContext context = buildContext(files)
        // the injection points of the source type also give it a definition of its own
        def definition = context.getBeanDefinitions(context.classLoader.loadClass(bean))
                .find { it.class.name.contains('$Application$') }
        def instance = context.getBean(definition)

        then:
        instance.values() == ['value'] * 4

        cleanup:
        context?.close()

        where:
        importingPackage | bean             || direct
        'library'        | 'library.Fields' || ['publicField', 'packageField', 'protectedField']
        'application'    | 'library.Fields' || ['publicField']
        // a package private member is not inherited by a type of another package
        'library'        | 'other.Child'    || ['publicField', 'protectedField']
        'other'          | 'other.Child'    || ['publicField']
        'application'    | 'other.Child'    || ['publicField']
    }

    private JavaFiles importOfBeanWithFields(String importingPackage, String bean) {
        JavaFiles files = new JavaFiles()
        files.add('library.Fields', '''
package library;

import jakarta.inject.Inject;
import java.util.List;

public class Fields {
    @Inject public String publicField;
    @Inject String packageField;
    @Inject protected String protectedField;
    @Inject private String privateField;

    public List<String> values() {
        return List.of(publicField, packageField, protectedField, privateField);
    }
}
''')
        files.add('other.Child', '''
package other;

public class Child extends library.Fields {
}
''')
        files.add(importingPackage + '.Application', """
package $importingPackage;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;
import io.micronaut.context.annotation.Import;

@Import(classes = ${bean}.class)
class Application {
}

@Factory
class Values {
    @Bean
    String value() {
        return "value";
    }
}
""")
        return files
    }

    private ClassReader definitionClass(JavaFiles files) {
        try (def parser = newJavaParser()) {
            def generated = parser.generate(files.files.collect { JavaFileObjects.forSourceString(it.key, it.value) } as JavaFileObject[])
            def definition = generated.find { it.name.contains('$Application$') && it.name.endsWith(BeanDefinitionWriter.CLASS_SUFFIX + '.class') }
            return new ClassReader(definition.openInputStream().withCloseable { it.bytes })
        }
    }

    void "test bean import with a private reflective constructor"() {
        given:
        ApplicationContext context = buildContext('''
package beanimporttest3;

import io.micronaut.context.annotation.Import;
import io.micronaut.inject.beanimport.fixtures.PrivateInjectConstructorBean;

@Import(classes = PrivateInjectConstructorBean.class)
class Application {}
''')

        expect:
        context.getBean(PrivateInjectConstructorBean) != null

        cleanup:
        context.close()
    }


    void 'test bean import preserves generic interface injection'() {
        given:
        ApplicationContext context = buildContext('''
package beanimporttest2;

import io.micronaut.context.annotation.Import;
import io.micronaut.inject.beanimport.fixtures.GenericInterface;
import io.micronaut.inject.beanimport.fixtures.ImportedGenericBean;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;

@Import(classes = ImportedGenericBean.class)
class Application {}

@Singleton
class GenericConsumer {
    @Inject
    GenericInterface<Object> genericInterface;
}
''')

        when:
        Class<?> consumerType = context.classLoader.loadClass('beanimporttest2.GenericConsumer')
        def consumer = context.getBean(consumerType)

        then:
        consumer.genericInterface.getClass().simpleName == 'ImportedGenericBean'
        context.getBeanDefinition(io.micronaut.inject.beanimport.fixtures.ImportedGenericBean)
                .getTypeArguments(io.micronaut.inject.beanimport.fixtures.GenericInterface)[0].type == Object

        cleanup:
        context.close()
    }

    void 'test bean import for package'() {
        given:
        ApplicationContext context = buildContext('''
package beanimporttest1;

@io.micronaut.context.annotation.Import(packages="io.smallrye.faulttolerance")
class Application {}
''')

        expect:
        context.containsBean(DefaultAsyncExecutorProvider)
        context.containsBean(CircuitBreakerMaintenanceImpl)
        context.containsBean(DefaultExistingCircuitBreakerNames)
        context.containsBean(DefaultFallbackHandlerProvider)
        context.getBeanDefinition(DefaultFallbackHandlerProvider)
                .injectedFields.size() == 1
        context.containsBean(DefaultFaultToleranceOperationProvider)
        context.getBeanDefinition(DefaultFaultToleranceOperationProvider)
                .getConstructor().arguments.length == 1
        context.containsBean(ExecutorHolder)
        context.getBeanDefinition(ExecutorHolder)
                .preDestroyMethods.size() == 1
        cleanup:
        context.close()
    }

    void 'test bean import for classes'() {
        given:
        ApplicationContext context = buildContext('''
package beanimporttest1;

import io.smallrye.faulttolerance.*;
@io.micronaut.context.annotation.Import(classes={
    DefaultAsyncExecutorProvider.class,
    CircuitBreakerMaintenanceImpl.class,
    DefaultExistingCircuitBreakerNames.class,
    DefaultFallbackHandlerProvider.class,
    DefaultFaultToleranceOperationProvider.class,
    ExecutorHolder.class,
})
class Application {}
''')

        expect:
        context.containsBean(DefaultAsyncExecutorProvider)
        context.containsBean(CircuitBreakerMaintenanceImpl)
        context.containsBean(DefaultExistingCircuitBreakerNames)
        context.containsBean(DefaultFallbackHandlerProvider)
        context.getBeanDefinition(DefaultFallbackHandlerProvider)
                .injectedFields.size() == 1
        context.containsBean(DefaultFaultToleranceOperationProvider)
        context.getBeanDefinition(DefaultFaultToleranceOperationProvider)
                .getConstructor().arguments.length == 1
        context.containsBean(ExecutorHolder)
        context.getBeanDefinition(ExecutorHolder)
                .preDestroyMethods.size() == 1
        cleanup:
        context.close()
    }
}
class UpstreamByteConstructorBean {

    private final byte[] bytes;

    public UpstreamByteConstructorBean(@Named("some-bytes") byte[] bytes) {
        this.bytes = bytes;
    }

    @Override
    public String toString() {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
