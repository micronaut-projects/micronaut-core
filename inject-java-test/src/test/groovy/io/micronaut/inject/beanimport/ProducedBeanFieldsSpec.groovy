package io.micronaut.inject.beanimport

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

class ProducedBeanFieldsSpec extends AbstractTypeElementSpec {

    void "test the fields of a produced bean are injected when its producer is in another package"() {
        given:
        ApplicationContext context = buildContext(new JavaFiles()
                .add('library.Producer', '''
package library;

public class Producer {
    public application.Product product() {
        return new application.Product();
    }
}
''')
                .add('application.Product', '''
package application;

import jakarta.inject.Inject;
import java.util.List;

public class Product {
    @Inject public String publicField;
    @Inject String packageField;
    @Inject protected String protectedField;
    @Inject private String privateField;

    public List<String> values() {
        return List.of(publicField, packageField, protectedField, privateField);
    }
}
''')
                .add('application.ProducerImport', '''
package application;

import io.micronaut.context.annotation.Bean;
import io.micronaut.context.annotation.Factory;

class ProducerImport {
}

@Factory
class Values {
    @Bean
    String value() {
        return "value";
    }
}
'''))

        when:
        def definition = context.getBeanDefinitions(context.classLoader.loadClass('application.Product'))
                .find { it.class.name.startsWith('library.') }

        then:
        context.getBean(definition).values() == ['value'] * 4

        cleanup:
        context?.close()
    }

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new ProducerImportVisitor()]
    }
}

class ProducerImportVisitor implements TypeElementVisitor<Object, Object> {

    @Override
    VisitorKind getVisitorKind() {
        return VisitorKind.ISOLATING
    }

    @Override
    void visitClass(ClassElement element, VisitorContext context) {
        if (element.name == 'application.ProducerImport') {
            element.addAssociatedBean(context.getClassElement('library.Producer').get())
                    .produceBeans(ElementQuery.ALL_METHODS.onlyDeclared().named('product'), { it.inject() })
        }
    }
}
