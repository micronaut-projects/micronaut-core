package io.micronaut.inject.factory

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

class FactoryListenerOfGeneratedEventSpec extends AbstractTypeElementSpec {

    void "a produced bean listens to an event whose type is generated in a later round"() {
        given:
        def context = buildContext('generatedevent.ListenerFactory', '''
package generatedevent;

import io.micronaut.context.annotation.Factory;
import io.micronaut.runtime.event.annotation.EventListener;
import jakarta.inject.Singleton;

@Factory
class ListenerFactory {
    @Singleton
    Listener listener() {
        return new Listener();
    }
}

class Listener {
    private int received;

    @EventListener
    void onCreated(Created event) {
        received++;
    }

    public int received() {
        return received;
    }
}
''')

        when:
        context.publishEvent(context.classLoader.loadClass('generatedevent.Created').getDeclaredConstructor().newInstance())

        then:
        getBean(context, 'generatedevent.Listener').received() == 1

        cleanup:
        context.close()
    }

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new EventGeneratingVisitor()]
    }

    static class EventGeneratingVisitor implements TypeElementVisitor<Object, Object> {

        private boolean generated

        @Override
        VisitorKind getVisitorKind() {
            return VisitorKind.ISOLATING
        }

        @Override
        void visitClass(ClassElement element, VisitorContext context) {
            if (!generated && element.name == 'generatedevent.ListenerFactory') {
                generated = true
                context.visitGeneratedSourceFile('generatedevent', 'Created', element).orElseThrow().write { writer ->
                    writer.write('package generatedevent;\n\npublic class Created {\n}\n')
                }
            }
        }
    }
}
