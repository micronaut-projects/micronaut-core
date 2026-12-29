package io.micronaut.kotlin.processing.beans.imports.library;

import io.micronaut.core.annotation.Introspected;

@Introspected(accessKind = Introspected.AccessKind.FIELD)
public class FieldBean {

    public String value = "field";
}
