package io.micronaut.kotlin.processing.beans.imports.library;

import jakarta.inject.Inject;
import jakarta.inject.Named;

@Named("qualified")
public class QualifiedBean {

    @Inject
    PlainBean plain;

    public PlainBean getPlain() {
        return plain;
    }

    @Named("nested")
    public static class Nested {
    }
}
