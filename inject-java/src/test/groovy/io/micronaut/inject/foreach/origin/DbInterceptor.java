package io.micronaut.inject.foreach.origin;

import io.micronaut.aop.MethodInterceptor;
import io.micronaut.aop.MethodInvocationContext;
import io.micronaut.context.BeanContext;
import io.micronaut.context.Qualifier;
import io.micronaut.context.annotation.Prototype;
import org.jspecify.annotations.Nullable;

@Prototype
public class DbInterceptor implements MethodInterceptor<Object, Object> {

    private final BeanContext beanContext;
    private final Qualifier<DbOperations> qualifier;

    DbInterceptor(BeanContext beanContext, @Nullable Qualifier<DbOperations> qualifier) {
        this.beanContext = beanContext;
        this.qualifier = qualifier;
    }

    @Override
    public Object intercept(MethodInvocationContext<Object, Object> context) {
        if (context.getMethodName().equals("qualifier")) {
            return String.valueOf(qualifier);
        }
        return beanContext.getBean(DbOperations.class, qualifier).name();
    }
}
