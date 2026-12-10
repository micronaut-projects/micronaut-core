package io.micronaut.aop;

import io.micronaut.aop.chain.MethodInterceptorChain;
import io.micronaut.aop.internal.InterceptorBindings;
import io.micronaut.context.ApplicationContext;
import io.micronaut.context.BeanRegistration;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.Requires;
import io.micronaut.context.event.ApplicationEventListener;
import io.micronaut.context.event.ApplicationEventPublisher;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.AnnotationUtil;
import io.micronaut.core.annotation.AnnotationValue;
import io.micronaut.core.type.Argument;
import io.micronaut.core.util.StringUtils;
import io.micronaut.inject.BeanDefinition;
import io.micronaut.inject.ExecutableMethod;
import io.micronaut.inject.annotation.AnnotationMetadataHierarchy;
import io.micronaut.inject.annotation.MutableAnnotationMetadata;
import io.micronaut.inject.qualifiers.Qualifiers;
import jakarta.inject.Singleton;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.infra.Blackhole;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class AopQualifiersEventsBenchmark {

    static final String ENABLED_PROPERTY = "benchmarks.aop-qualifiers-events.enabled";

    private ApplicationContext context;
    private ApplicationEventPublisher<Object> objectEventPublisher;
    private ApplicationEventPublisher<SampleEvent> typedEventPublisher;
    private SampleEvent sampleEvent;

    private InterceptorRegistry interceptorRegistry;
    private ExecutableMethod<AdvisedService, ?> advisedMethod;
    private ExecutableMethod<AdvisedService, ?> noArgMethod;
    private AdvisedService advisedService;
    private Collection<BeanRegistration<Interceptor<AdvisedService, ?>>> interceptorRegistrations;
    private Collection<BeanDefinition<Interceptor>> interceptorDefinitions;

    private AnnotationMetadata methodHierarchyMetadata;
    private AnnotationMetadata flatInterceptorMetadata;
    private ExactInterceptorBindingQualifier<Interceptor> exactQualifier;
    private Qualifier<Interceptor> bindingQualifier;

    private Qualifier<ApplicationEventListener> typeArgQualifier;
    private Collection<BeanDefinition<ApplicationEventListener>> listenerDefinitions;

    private Qualifier<SampleHandler> closestTypeArgQualifier;
    private Collection<BeanDefinition<SampleHandler>> handlerDefinitions;

    private Interceptor<AdvisedService, Object>[] emptyInterceptors;

    @SuppressWarnings({"unchecked", "rawtypes"})
    @Setup
    public void setUp() {
        context = ApplicationContext.run(Map.of(ENABLED_PROPERTY, true));
        objectEventPublisher = context.getBean(Argument.of(ApplicationEventPublisher.class, Object.class));
        typedEventPublisher = context.getBean(Argument.of(ApplicationEventPublisher.class, SampleEvent.class));
        sampleEvent = new SampleEvent("payload");
        // Warm up lazy listener caches
        objectEventPublisher.publishEvent(sampleEvent);
        typedEventPublisher.publishEvent(sampleEvent);

        interceptorRegistry = context.getBean(InterceptorRegistry.class);
        BeanDefinition<AdvisedService> serviceDef = context.getBeanDefinition(AdvisedService.class);
        advisedService = context.getBean(AdvisedService.class);
        advisedMethod = (ExecutableMethod<AdvisedService, ?>) serviceDef.getRequiredMethod("compute", String.class);
        noArgMethod = (ExecutableMethod<AdvisedService, ?>) serviceDef.getRequiredMethod("ping");

        Collection<BeanRegistration<Interceptor>> rawRegs = context.getBeanRegistrations(Interceptor.class);
        interceptorRegistrations = new ArrayList<>(rawRegs.size());
        for (BeanRegistration<Interceptor> reg : rawRegs) {
            interceptorRegistrations.add((BeanRegistration) reg);
        }
        interceptorDefinitions = context.getBeanDefinitions(Interceptor.class);

        MutableAnnotationMetadata classMeta = new MutableAnnotationMetadata();
        classMeta.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", BenchAdviceA.class.getName(), "kind", InterceptorKind.AROUND));
        MutableAnnotationMetadata methodMeta = new MutableAnnotationMetadata();
        methodMeta.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", BenchAdviceB.class.getName(), "kind", InterceptorKind.AROUND));
        methodHierarchyMetadata = new AnnotationMetadataHierarchy(classMeta, methodMeta);

        MutableAnnotationMetadata flatMeta = new MutableAnnotationMetadata();
        flatMeta.addAnnotation(AnnotationUtil.ANN_INTERCEPTOR_BINDING, Map.of("value", BenchAdviceA.class.getName(), "kind", InterceptorKind.AROUND));
        flatInterceptorMetadata = flatMeta;

        exactQualifier = ExactInterceptorBindingQualifier.of(advisedMethod.getAnnotationMetadata(), InterceptorKind.AROUND);
        bindingQualifier = Qualifiers.byInterceptorBinding(advisedMethod.getAnnotationMetadata());

        typeArgQualifier = Qualifiers.byTypeArguments(SampleEvent.class);
        listenerDefinitions = context.getBeanDefinitions(ApplicationEventListener.class);

        closestTypeArgQualifier = Qualifiers.byTypeArgumentsClosest(SubPayload.class);
        handlerDefinitions = context.getBeanDefinitions(SampleHandler.class);

        emptyInterceptors = new Interceptor[0];
    }

    @TearDown
    public void tearDown() {
        if (context != null) {
            context.close();
        }
    }

    @Benchmark
    public void publishEventUntyped() {
        objectEventPublisher.publishEvent(sampleEvent);
    }

    @Benchmark
    public void publishEventTyped() {
        typedEventPublisher.publishEvent(sampleEvent);
    }

    @Benchmark
    public Object resolveMethodInterceptors() {
        return interceptorRegistry.resolveInterceptors(advisedMethod, interceptorRegistrations, InterceptorKind.AROUND);
    }

    @Benchmark
    public Object resolveInterceptorValuesHierarchy() {
        return InterceptorBindings.resolveInterceptorValues(methodHierarchyMetadata, InterceptorKind.AROUND);
    }

    @Benchmark
    public Object resolveInterceptorValuesFlat() {
        return InterceptorBindings.resolveInterceptorValues(flatInterceptorMetadata, InterceptorKind.AROUND);
    }

    @Benchmark
    public void exactInterceptorBindingMatches(Blackhole bh) {
        for (BeanDefinition<Interceptor> def : interceptorDefinitions) {
            bh.consume(exactQualifier.matches(def.getAnnotationMetadata()));
        }
    }

    @Benchmark
    public Object interceptorBindingQualifierFilter() {
        return bindingQualifier.filter(Interceptor.class, interceptorDefinitions);
    }

    @Benchmark
    public Object typeArgumentQualifierFilter() {
        return typeArgQualifier.filter(ApplicationEventListener.class, listenerDefinitions);
    }

    @Benchmark
    public Object closestTypeArgumentQualifierFilter() {
        return closestTypeArgQualifier.filter(SampleHandler.class, handlerDefinitions);
    }

    @Benchmark
    @SuppressWarnings({"unchecked", "rawtypes"})
    public Object interceptorChainGetParametersEmpty() {
        return new MethodInterceptorChain<>(emptyInterceptors, advisedService, (ExecutableMethod) noArgMethod).getParameters();
    }

    public record SampleEvent(String data) {
    }

    public record OtherEventA(String data) {
    }

    public record OtherEventB(String data) {
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class SampleEventListener implements ApplicationEventListener<SampleEvent> {
        private int count;

        @Override
        public void onApplicationEvent(SampleEvent event) {
            count++;
        }

        public int getCount() {
            return count;
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class OtherEventAListener implements ApplicationEventListener<OtherEventA> {
        @Override
        public void onApplicationEvent(OtherEventA event) {
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class OtherEventBListener implements ApplicationEventListener<OtherEventB> {
        @Override
        public void onApplicationEvent(OtherEventB event) {
        }
    }

    public static class BasePayload {
    }

    public static class MidPayload extends BasePayload {
    }

    public static class SubPayload extends MidPayload {
    }

    public interface SampleHandler<T> {
        void handle(T value);
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class BasePayloadHandler implements SampleHandler<BasePayload> {
        @Override
        public void handle(BasePayload value) {
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class MidPayloadHandler implements SampleHandler<MidPayload> {
        @Override
        public void handle(MidPayload value) {
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class SubPayloadHandler implements SampleHandler<SubPayload> {
        @Override
        public void handle(SubPayload value) {
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class StringHandler implements SampleHandler<String> {
        @Override
        public void handle(String value) {
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    public static class IntegerHandler implements SampleHandler<Integer> {
        @Override
        public void handle(Integer value) {
        }
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface BenchAdviceA {
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface BenchAdviceB {
    }

    @Around
    @Retention(RetentionPolicy.RUNTIME)
    @Target({ElementType.TYPE, ElementType.METHOD})
    public @interface BenchAdviceC {
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    @InterceptorBean(BenchAdviceA.class)
    public static class BenchInterceptorA implements MethodInterceptor<Object, Object> {
        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            return context.proceed();
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    @InterceptorBean(BenchAdviceB.class)
    public static class BenchInterceptorB implements MethodInterceptor<Object, Object> {
        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            return context.proceed();
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    @InterceptorBean(BenchAdviceC.class)
    public static class BenchInterceptorC implements MethodInterceptor<Object, Object> {
        @Override
        public Object intercept(MethodInvocationContext<Object, Object> context) {
            return context.proceed();
        }
    }

    @Singleton
    @Requires(property = ENABLED_PROPERTY, value = StringUtils.TRUE)
    @BenchAdviceA
    public static class AdvisedService {
        @BenchAdviceB
        public String compute(String input) {
            return input;
        }

        @BenchAdviceA
        public String ping() {
            return "pong";
        }
    }
}
