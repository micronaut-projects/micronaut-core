package io.micronaut.kotlin.processing.beans.imports.library;

import jakarta.inject.Inject;

public abstract class InjectedSupertype {

    public boolean methodInjected;
    public boolean fieldInjectedBeforeMethod;

    @Inject
    public void inject(PlainBean plain) {
        methodInjected = true;
        fieldInjectedBeforeMethod = hasSubtypeField();
    }

    protected abstract boolean hasSubtypeField();
}
