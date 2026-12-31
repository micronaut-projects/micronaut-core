package io.micronaut.context;

import io.micronaut.context.annotation.ConfigurationProperties;
import io.micronaut.context.env.PropertySource;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.inject.annotation.DefaultAnnotationMetadata;
import org.junit.jupiter.api.Test;

import java.lang.annotation.Annotation;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class AbstractInitializableBeanDefinitionCliPrefixTest {

    static final class DummyConfig {
    }

    static class TestConfigBeanDefinition extends AbstractInitializableBeanDefinition<DummyConfig> {
        TestConfigBeanDefinition(AnnotationMetadata annotationMetadata) {
            super(
                DummyConfig.class,
                null,
                annotationMetadata,
                null,
                null,
                null,
                null,
                null,
                new PrecalculatedInfo(
                    Optional.empty(),
                    false,
                    false,
                    true,
                    false,
                    false,
                    false,
                    false
                )
            );
        }

        @Override
        public DummyConfig instantiate(BeanResolutionContext resolutionContext, BeanContext context) {
            return new DummyConfig();
        }
    }

    @Test
    void placeholderCliPrefixUpdatesAfterEnvironmentRefresh() {
        String configPropsAnn = ConfigurationProperties.class.getName();
        Map<CharSequence, Object> members = Map.of("value", "demo", "cliPrefix", "${my.cli.prefix}");
        DefaultAnnotationMetadata rawMetadata = new DefaultAnnotationMetadata(
            Map.of(configPropsAnn, members),
            null,
            null,
            Map.of(configPropsAnn, members),
            null,
            true
        );

        Map<String, Object> props = new HashMap<>();
        props.put("my.cli.prefix", "first-");

        try (ApplicationContext context = ApplicationContext.builder()
            .propertySources(PropertySource.of("dynamic", props))
            .start()) {
            TestConfigBeanDefinition definition = new TestConfigBeanDefinition(rawMetadata);
            definition.configure(context.getEnvironment());

            assertEquals("first-value", definition.resolveCliOption("value"));

            props.put("my.cli.prefix", "second-");
            context.getEnvironment().refresh();

            assertEquals("second-value", definition.resolveCliOption("value"));
        }
    }

    @Test
    void evaluatedExpressionCliPrefixIsResolvedOnEveryLookup() {
        String configPropsAnn = ConfigurationProperties.class.getName();
        Map<CharSequence, Object> members = Map.of("value", "demo", "cliPrefix", "first-");
        String[] currentPrefix = {"first-"};
        DefaultAnnotationMetadata evaluatedMetadata = new DefaultAnnotationMetadata(
            Map.of(configPropsAnn, members),
            null,
            null,
            Map.of(configPropsAnn, members),
            null,
            false,
            true
        ) {
            @Override
            public Optional<String> stringValue(Class<? extends Annotation> annotation, String member) {
                if (annotation == ConfigurationProperties.class && "cliPrefix".equals(member)) {
                    // stands for a #{...} expression whose result depends on a bean or the environment
                    return Optional.of(currentPrefix[0]);
                }
                return super.stringValue(annotation, member);
            }
        };
        TestConfigBeanDefinition definition = new TestConfigBeanDefinition(evaluatedMetadata) {
            @Override
            public AnnotationMetadata getAnnotationMetadata() {
                // the metadata as an evaluation in a context would answer it, without a context to evaluate in
                return evaluatedMetadata;
            }
        };

        assertEquals("first-value", definition.resolveCliOption("value"));
        currentPrefix[0] = "second-";
        assertEquals("second-value", definition.resolveCliOption("value"));
    }

    @Test
    void literalAndAbsentCliPrefixAreCachedSafely() {
        String configPropsAnn = ConfigurationProperties.class.getName();
        Map<CharSequence, Object> literalMembers = Map.of("value", "demo", "cliPrefix", "opt-");
        DefaultAnnotationMetadata literalMetadata = new DefaultAnnotationMetadata(
            Map.of(configPropsAnn, literalMembers),
            null,
            null,
            Map.of(configPropsAnn, literalMembers),
            null,
            false
        );
        TestConfigBeanDefinition literalDef = new TestConfigBeanDefinition(literalMetadata);
        assertEquals("opt-foo", literalDef.resolveCliOption("foo"));
        assertEquals("opt-bar", literalDef.resolveCliOption("bar"));

        Map<CharSequence, Object> noPrefixMembers = Map.of("value", "demo");
        DefaultAnnotationMetadata noPrefixMetadata = new DefaultAnnotationMetadata(
            Map.of(configPropsAnn, noPrefixMembers),
            null,
            null,
            Map.of(configPropsAnn, noPrefixMembers),
            null,
            false
        );
        TestConfigBeanDefinition noPrefixDef = new TestConfigBeanDefinition(noPrefixMetadata);
        assertNull(noPrefixDef.resolveCliOption("foo"));
        assertNull(noPrefixDef.resolveCliOption("bar"));
    }
}
