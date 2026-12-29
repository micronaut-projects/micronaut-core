package io.micronaut.kotlin.processing.beans.imports.library;

import jakarta.inject.Inject;

public class InjectedSubtype extends InjectedSupertype {

    @Inject
    public PlainBean subtypeField;

    @Override
    protected boolean hasSubtypeField() {
        return subtypeField != null;
    }
}
