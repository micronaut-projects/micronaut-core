package io.micronaut.inject.visitor.beans.builder;

import io.micronaut.context.annotation.Executable;
import io.micronaut.core.annotation.Introspected;

/**
 * Builders whose creator method declares a subtype of the introspected type.
 */
public final class TestBuildSubtypes {

    private TestBuildSubtypes() {
    }

    public static class Product {
        private final String name;

        Product(String name) {
            this.name = name;
        }

        public String getName() {
            return name;
        }
    }

    @Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = WithArgument.Builder.class))
    public interface WithArgument {
        String getName();

        final class Implementation extends Product implements WithArgument {
            Implementation(String name) {
                super(name);
            }
        }

        final class Builder {
            private String name;

            public Builder name(String name) {
                this.name = name;
                return this;
            }

            public Implementation build(String company) {
                return new Implementation(company + " " + name);
            }
        }
    }

    @Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = BuilderIsImplementation.Builder.class))
    public interface BuilderIsImplementation {
        String getName();

        class Implementation extends Product implements BuilderIsImplementation {
            Implementation(String name) {
                super(name);
            }
        }

        final class Builder extends Implementation {
            private String value;

            public Builder() {
                super("builder");
            }

            public Builder name(String name) {
                this.value = name;
                return this;
            }

            public Implementation build() {
                return new Implementation(value);
            }
        }
    }

    @Introspected(builder = @Introspected.IntrospectionBuilder(builderClass = IntrospectedBuilder.Builder.class, creatorMethod = "finish"))
    public interface IntrospectedBuilder {
        String getName();

        final class Implementation extends Product implements IntrospectedBuilder {
            Implementation(String name) {
                super(name);
            }
        }

        @Introspected
        final class Builder {
            private String name;

            @Executable
            public Builder name(String name) {
                this.name = name;
                return this;
            }

            @Executable
            public IntrospectedBuilder preview() {
                return new Implementation("preview");
            }

            @Executable
            public Implementation finish() {
                return new Implementation(name);
            }
        }
    }
}
