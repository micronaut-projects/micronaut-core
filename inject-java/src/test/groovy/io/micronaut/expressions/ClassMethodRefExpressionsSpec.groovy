package io.micronaut.expressions

import io.micronaut.annotation.processing.test.AbstractEvaluatedExpressionsSpec

class ClassMethodRefExpressionsSpec extends AbstractEvaluatedExpressionsSpec {

    void "test evaluating method reference defined on the class"() {
        given:
            def ctx = buildContext('tst.MyBean', """

            package tst;

            import io.micronaut.context.annotation.Executable;
            import jakarta.inject.Singleton;
            import io.micronaut.aop.Around;
            import io.micronaut.context.annotation.Type;
            import java.lang.annotation.*;

            import static java.lang.annotation.RetentionPolicy.RUNTIME;

            import io.micronaut.aop.MethodInterceptor;
            import io.micronaut.aop.MethodInvocationContext;

            @Singleton
            class ProxyAroundInterceptor implements MethodInterceptor<Object, Object> {

                @Override
                public Object intercept(MethodInvocationContext<Object, Object> context) {
                    if (context.getName().equals("callMe")) {
                        return context.proceed() + " " + context.stringValue("tst.CustomAnnotation").orElseThrow();
                    }
                    return context.proceed();
                }
            }

            @Around
            @Type(ProxyAroundInterceptor.class)
            @Documented
            @Retention(RUNTIME)
            @Target({ElementType.TYPE, ElementType.ANNOTATION_TYPE})
            @interface ProxyAround {
            }

            @Singleton
            @ProxyAround
            @CustomAnnotation("#{ this.getNumber() }")
            class MyBean {

                @Executable
                int getNumber() {
                    return 123;
                }

                @Executable
                String callMe() {
                    return "Abc";
                }

            }

            @interface CustomAnnotation {
                String value();
            }

        """)


            def bean = ctx.getBean(ctx.getClassLoader().loadClass("tst.MyBean"))
        expect:
            bean.callMe() == "Abc 123"

        cleanup:
            ctx.stop()
    }

    void "test an expression of an inherited method refers to each class inheriting it as this"() {
        given:
            def ctx = buildContext('''

            package tst;

            import io.micronaut.aop.Around;
            import io.micronaut.aop.InterceptorBean;
            import io.micronaut.aop.MethodInterceptor;
            import io.micronaut.aop.MethodInvocationContext;
            import jakarta.inject.Singleton;
            import java.lang.annotation.Retention;

            import static java.lang.annotation.RetentionPolicy.RUNTIME;

            @Around
            @Retention(RUNTIME)
            @interface Described {
                String value();
            }

            @Singleton
            @InterceptorBean(Described.class)
            class DescribedInterceptor implements MethodInterceptor<Object, Object> {
                @Override
                public Object intercept(MethodInvocationContext<Object, Object> context) {
                    return context.proceed() + " " + context.stringValue(Described.class).orElseThrow();
                }
            }

            abstract class Base<T> {

                public abstract int getNumber();

                public abstract T getName();

                @Described("#{ this.number } #{ this.getName() }")
                public String callMe() {
                    return "Abc";
                }
            }

            @Singleton
            class First extends Base<String> {
                @Override
                public int getNumber() {
                    return 1;
                }

                @Override
                public String getName() {
                    return "one";
                }
            }

            @Singleton
            class Second extends Base<String> {
                @Override
                public int getNumber() {
                    return 2;
                }

                @Override
                public String getName() {
                    return "two";
                }
            }
        ''')

        expect:
            ctx.getBean(ctx.classLoader.loadClass("tst.First")).callMe() == "Abc 1 one"
            ctx.getBean(ctx.classLoader.loadClass("tst.Second")).callMe() == "Abc 2 two"

        cleanup:
            ctx.stop()
    }

    void "test an expression of an inherited method can use members only the class inheriting it has"() {
        given:
            def ctx = buildContext('''

            package tst;

            import io.micronaut.aop.Around;
            import io.micronaut.aop.InterceptorBean;
            import io.micronaut.aop.MethodInterceptor;
            import io.micronaut.aop.MethodInvocationContext;
            import jakarta.inject.Singleton;
            import java.lang.annotation.Retention;

            import static java.lang.annotation.RetentionPolicy.RUNTIME;

            @Around
            @Retention(RUNTIME)
            @interface Described {
                String value();
            }

            @Singleton
            @InterceptorBean(Described.class)
            class DescribedInterceptor implements MethodInterceptor<Object, Object> {
                @Override
                public Object intercept(MethodInvocationContext<Object, Object> context) {
                    return context.proceed() + " " + context.stringValue(Described.class).orElseThrow();
                }
            }

            abstract class Base {

                @Described("#{ this.name } #{ text }")
                public String callMe(String text) {
                    return "Abc";
                }
            }

            @Singleton
            class Only extends Base {
                public String getName() {
                    return "only";
                }
            }
        ''')

        expect:
            ctx.getBean(ctx.classLoader.loadClass("tst.Only")).callMe("x") == "Abc only x"

        cleanup:
            ctx.stop()
    }

}
