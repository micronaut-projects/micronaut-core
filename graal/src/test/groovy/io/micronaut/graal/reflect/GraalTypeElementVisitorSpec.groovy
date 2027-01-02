package io.micronaut.graal.reflect

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.core.annotation.AnnotationValue
import io.micronaut.core.annotation.ReflectionConfig
import io.micronaut.core.annotation.TypeHint
import io.micronaut.core.graal.GraalReflectionConfigurer
import io.micronaut.core.reflect.ClassUtils

import java.lang.reflect.Constructor
import java.lang.reflect.Field
import java.lang.reflect.Method

class GraalTypeElementVisitorSpec extends AbstractTypeElementSpec {

    void "an @Introspected class doesn't add anything to reflect.json"() {
        when:
        buildReflectionConfigurer( 'test.Test', '''
package test;

import io.micronaut.core.annotation.Introspected;

@Introspected
class Test {

}

''')

        then:
        thrown(ClassNotFoundException)
    }

    void "test write reflect.json for @TypeHint with classes"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

@TypeHint(Bar.class)
class Test {

}

class Bar {}

''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Bar'
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]
    }

    void "test write reflect.json for @ReflectionConfig with classes"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

@ReflectionConfig(
    type = Bar.class,
    accessType = TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS,
    methods = @ReflectionConfig.ReflectiveMethodConfig(
            name = "foo"
    )
)
class Test {

}

class Bar {}

''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Bar'
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]
        config.getAnnotations("methods").size() == 1
        config.getAnnotations("methods").first().stringValue("name").get() == 'foo'
    }

    void "test write reflect.json for @TypeHint with classes and type names"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

@TypeHint(value = Bar.class, typeNames = "java.lang.String")
class Test {

}

class Bar {}

''')

        when:
        List<AnnotationValue<ReflectionConfig>> configs = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig)

        then:
        configs.size() == 2

        when:
        AnnotationValue<ReflectionConfig> config = configs.find {it.stringValue("type").get() == 'test.Bar' }

        then:
        config
        config.stringValue("type").get() == 'test.Bar'
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]

        when:
        config = configs.find {it.classValue("type").get() == String }

        then:
        config
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]

    }

    void "test write reflect.json for @TypeHint with classes and arrays"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

@TypeHint(value = {Bar.class, String[].class})
class Test {

}

class Bar {}

''')

        when:
        def configs = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig)

        then:
        configs.size() == 2

        when:
        def config = configs.find {it.stringValue("type").get() == 'test.Bar' }

        then:
        config
        config.stringValue("type").get() == 'test.Bar'
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]

        when:
        config = configs.find {it.classValue("type").get() == String[].class }

        then:
        config
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS] as TypeHint.AccessType[]

    }

    void "test write reflect.json for @TypeHint with access type"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

import io.micronaut.core.annotation.*;

@TypeHint(value=Bar.class, accessType = TypeHint.AccessType.ALL_PUBLIC_METHODS)
class Test {

}

class Bar {}

''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Bar'
        config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.ALL_PUBLIC_METHODS] as TypeHint.AccessType[]
    }

    void "test write reflect.json for @ReflectiveAccess with access type"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

class Test {

    @ReflectiveAccess
    private String name;

    @ReflectiveAccess
    public String getFoo() {
        return name;
    }
}


''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.enumValues("accessType", TypeHint.AccessType) == [] as TypeHint.AccessType[]
        config.getAnnotations("methods").size() == 1
        config.getAnnotations("methods").first().stringValue("name").get() == 'getFoo'
        config.getAnnotations("fields").size() == 1
        config.getAnnotations("fields").first().stringValue("name").get() == 'name'
    }

    void "test write reflect config for @Inject on private fields or methods"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;

@jakarta.inject.Singleton
class Test {

    @jakarta.inject.Inject
    private String name;

    @jakarta.inject.Inject
    private void setFoo(Other other) {
    }
}

class Other {}
''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.enumValues("accessType", TypeHint.AccessType) == [] as TypeHint.AccessType[]
        config.getAnnotations("methods").size() == 1
        config.getAnnotations("methods").first().stringValue("name").get() == 'setFoo'
        config.getAnnotations("fields").size() == 1
        config.getAnnotations("fields").first().stringValue("name").get() == 'name'
    }

    void "test write reflect config for a private @Inject constructor"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.ReflectiveAccess;

@jakarta.inject.Singleton
class Test {

    @jakarta.inject.Inject
    @ReflectiveAccess
    private Test(Other other) {
    }

    public Test() {
    }
}

@jakarta.inject.Singleton
class Other {}
''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.getAnnotations("methods").size() == 1
        config.getAnnotations("methods").first().stringValue("name").get() == '<init>'
        config.getAnnotations("methods").first().annotationClassValues("parameterTypes")*.name == ['test.Other']
    }

    void "test write reflect config for @Inject on inherited inaccessible fields and methods"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.*;
import io.micronaut.graal.reflect.other.TestParent;

@jakarta.inject.Singleton
class Test extends TestParent {
}

class Other {}
''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'io.micronaut.graal.reflect.other.TestParent'
        config.enumValues("accessType", TypeHint.AccessType) == [] as TypeHint.AccessType[]
        config.getAnnotations("methods").size() == 2
        config.getAnnotations("methods").get(0).stringValue("name").get() == 'packagePrivateMethod'
        config.getAnnotations("methods").get(1).stringValue("name").get() == 'privateMethod'
        config.getAnnotations("fields").size() == 2
        config.getAnnotations("fields").get(0).stringValue("name").get() == 'packagePrivateField'
        config.getAnnotations("fields").get(1).stringValue("name").get() == 'privateField'
    }

    void "test write reflect.json for @ReflectiveAccess with inheritance"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.HTTPCheck', '''
package test;

import io.micronaut.core.annotation.*;

@Introspected
class HTTPCheck extends NewCheck {

    private String interval;

    @ReflectiveAccess
    protected void setInterval(String interval) {
        this.interval = interval;
    }
}
abstract class NewCheck {

    private String status;

    @ReflectiveAccess
    protected void setStatus(String status) {
        this.status = status;
    }
}


''')

        when:
        // New check is returned first because the methods from the subtype are processed first
        AnnotationValue<ReflectionConfig> httpCheck = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).get(1)
        AnnotationValue<ReflectionConfig> newCheck = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).get(0)

        then:
        httpCheck
        httpCheck.stringValue("type").get() == 'test.HTTPCheck'
        httpCheck.enumValues("accessType", TypeHint.AccessType) == [] as TypeHint.AccessType[]
        httpCheck.getAnnotations("methods").size() == 1
        httpCheck.getAnnotations("methods").first().stringValue("name").get() == 'setInterval'
        httpCheck.getAnnotations("methods").first().classValues("parameterTypes") == [String] as Class[]
        newCheck.stringValue("type").get() == 'test.NewCheck'
        newCheck.enumValues("accessType", TypeHint.AccessType) == [] as TypeHint.AccessType[]
        newCheck.getAnnotations("methods").size() == 1
        newCheck.getAnnotations("methods").first().stringValue("name").get() == 'setStatus'
        newCheck.getAnnotations("methods").first().classValues("parameterTypes") == [String] as Class[]
    }

    void "test write reflect.json for @ReflectiveAccess with classes"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.ReflectiveAccess;

@ReflectiveAccess
class Test {

}
''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.enumValues("accessType", TypeHint.AccessType) as Set == [TypeHint.AccessType.ALL_PUBLIC_METHODS, TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS, TypeHint.AccessType.ALL_DECLARED_FIELDS] as Set
        config.getAnnotations("methods").first().stringValue("name").get() == '<init>'
    }

    void "test write reflect.json for @Entity with classes"() {

        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;


@javax.persistence.Entity
class Test {


    enum InnerEnum {
        ONE, TWO;
    }
}
''')

        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.enumValues("accessType", TypeHint.AccessType) as Set == [TypeHint.AccessType.ALL_PUBLIC_METHODS, TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS, TypeHint.AccessType.ALL_DECLARED_FIELDS] as Set
        config.getAnnotations("methods").size() == 1
        config.getAnnotations("methods").first().stringValue("name").get() == '<init>'

        when:
        configurer = buildReflectionConfigurer('test.Test$InnerEnum', '''
package test;


@javax.persistence.Entity
class Test {


    enum InnerEnum {
        ONE, TWO;
    }
}
''')
        config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test$InnerEnum'

    }

    void "test write reflect.json for @ReflectiveAccess with enums"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.ReflectiveAccess;

@ReflectiveAccess
enum Test {
    A, B
}
''')


        when:
        AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
        config
        config.stringValue("type").get() == 'test.Test'
        config.enumValues("accessType", TypeHint.AccessType) as Set == [TypeHint.AccessType.ALL_PUBLIC_METHODS, TypeHint.AccessType.ALL_DECLARED_CONSTRUCTORS, TypeHint.AccessType.ALL_DECLARED_FIELDS] as TypeHint.AccessType[] as Set
        config.getAnnotations("methods").size() == 2 // Two methods from Enum

    }

    void "test dynamic proxy"() {
        given:
            GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Foobar', '''
package test;

import io.micronaut.core.annotation.*;

@TypeHint(value = Bar.class, accessType = TypeHint.AccessType.DYNAMIC_PROXY)
class Foobar {
}

interface Bar {
}

''')

        when:
            AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
            config
            config.stringValue("type").get() == 'test.Bar'
            config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.DYNAMIC_PROXY] as TypeHint.AccessType[]
    }

    void "test dynamic proxy 2"() {
        given:
            GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Foobar', '''
package test;

import io.micronaut.core.annotation.*;

@TypeHint(accessType = TypeHint.AccessType.DYNAMIC_PROXY)
interface Foobar {
}

''')

        when:
            AnnotationValue<ReflectionConfig> config = configurer.getAnnotationMetadata().getAnnotationValuesByType(ReflectionConfig).first()

        then:
            config
            config.stringValue("type").get() == 'test.Foobar'
            config.enumValues("accessType", TypeHint.AccessType) == [TypeHint.AccessType.DYNAMIC_PROXY] as TypeHint.AccessType[]
    }

    void "test @ReflectionConfig registers methods with primitive, array and nested parameter types"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.ReflectionConfig;
import io.micronaut.core.annotation.ReflectionConfig.ReflectiveMethodConfig;

@ReflectionConfig(
    type = Bar.class,
    methods = {
        @ReflectiveMethodConfig(name = "<init>", parameterTypes = int.class),
        @ReflectiveMethodConfig(name = "none"),
        @ReflectiveMethodConfig(name = "reference", parameterTypes = String.class),
        @ReflectiveMethodConfig(name = "primitive", parameterTypes = boolean.class),
        @ReflectiveMethodConfig(name = "mixed", parameterTypes = {String.class, long.class}),
        @ReflectiveMethodConfig(name = "arrays", parameterTypes = {int[].class, String[].class, String[][].class}),
        @ReflectiveMethodConfig(name = "nested", parameterTypes = {Bar.Nested.class, Bar.Nested[].class})
    }
)
class Test {
}

class Bar {
    Bar(int i) {}
    void none() {}
    void reference(String s) {}
    void primitive(boolean b) {}
    void mixed(String s, long l) {}
    void arrays(int[] i, String[] s, String[][] ss) {}
    void nested(Nested n, Nested[] ns) {}

    static class Nested {}
}
''')
        def context = new RecordingContext(configurer.getClass().classLoader)
        def type = context.findClassByName('test.Bar')

        when:
        configurer.configure(context)

        then:
        context.constructors == type.declaredConstructors as Set
        context.methods == type.declaredMethods as Set
        context.methods.size() == 6
    }

    void "test @ReflectiveAccess registers methods with primitive, array and nested parameter types"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test', '''
package test;

import io.micronaut.core.annotation.ReflectiveAccess;

class Test {
    @ReflectiveAccess
    void primitive(boolean b) {}

    @ReflectiveAccess
    void arrays(int[] i, int[][] ii, String[] s, String[][] ss) {}

    @ReflectiveAccess
    void nested(Nested n, Nested[] ns) {}

    static class Nested {}
}
''')
        def context = new RecordingContext(configurer.getClass().classLoader)

        when:
        configurer.configure(context)

        then:
        context.methods == context.findClassByName('test.Test').declaredMethods as Set
        context.methods.size() == 3
    }

    void "test @ReflectiveAccess registers a field of a nested class"() {
        given:
        GraalReflectionConfigurer configurer = buildReflectionConfigurer('test.Test$Nested', '''
package test;

import io.micronaut.core.annotation.ReflectiveAccess;

class Test {
    static class Nested {
        @ReflectiveAccess
        private String name;
    }
}
''')
        def context = new RecordingContext(configurer.getClass().classLoader)

        when:
        configurer.configure(context)

        then:
        context.fields == [context.findClassByName('test.Test$Nested').getDeclaredField('name')] as Set
    }

    /**
     * Looks up types the way the native image feature does: by binary name or primitive keyword.
     */
    private static class RecordingContext implements GraalReflectionConfigurer.ReflectionConfigurationContext {
        final Set<Method> methods = []
        final Set<Field> fields = []
        final Set<Constructor<?>> constructors = []
        private final ClassLoader classLoader

        RecordingContext(ClassLoader classLoader) {
            this.classLoader = classLoader
        }

        @Override
        Class<?> findClassByName(String name) {
            try {
                return ClassUtils.getPrimitiveType(name).orElse(null) ?: Class.forName(name, false, classLoader)
            } catch (ClassNotFoundException ignored) {
                return null
            }
        }

        @Override
        void register(Class<?>... types) {
            // only the registered members are of interest here
        }

        @Override
        void register(Method... methods) {
            this.methods.addAll(methods)
        }

        @Override
        void register(Field... fields) {
            this.fields.addAll(fields)
        }

        @Override
        void register(Constructor<?>... constructors) {
            this.constructors.addAll(constructors)
        }

        @Override
        void registerDynamicProxy(Class<?>... interfaces) {
            // only the registered members are of interest here
        }
    }
}
