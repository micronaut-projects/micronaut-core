package io.micronaut.inject.visitor.beans.builder;

import io.micronaut.core.annotation.Introspected;

@Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = TestBuildInterface.Builder.class))
public interface TestBuildInterface {
    String getName();

    final class Builder {
        private String name;

        public Builder name(String name) {
            this.name = name;
            return this;
        }

        public Implementation build() {
            return new Implementation(name);
        }
    }

    final class Implementation implements TestBuildInterface {
        private final String name;

        private Implementation(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }
    }
}
