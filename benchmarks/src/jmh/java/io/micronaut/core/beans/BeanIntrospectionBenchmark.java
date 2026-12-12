package io.micronaut.core.beans;

import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Introspected;
import io.micronaut.core.type.Argument;
import io.micronaut.inject.beans.AbstractInitializableBeanIntrospection;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.infra.Blackhole;

import java.util.Map;
import java.util.concurrent.TimeUnit;

@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
public class BeanIntrospectionBenchmark {

    BeanIntrospector clIntrospector;
    BeanIntrospection<SamplePojo> pojoIntrospection;
    BeanIntrospection<SampleRecord> recordIntrospection;
    BeanProperty<SamplePojo, Object> stringProp;
    BeanWrapper<SamplePojo> wrapper;
    SamplePojo pojo;
    BeanIntrospectionMap<SamplePojo> map;
    AbstractInitializableBeanIntrospection.BeanPropertyRef<Object>[] pojoRefs;
    AbstractInitializableBeanIntrospection.BeanPropertyRef<Object>[] recordRefs;

    @SuppressWarnings("unchecked")
    @Setup
    public void setUp() {
        clIntrospector = BeanIntrospector.forClassLoader(SamplePojo.class.getClassLoader());
        pojoIntrospection = BeanIntrospector.SHARED.getIntrospection(SamplePojo.class);
        recordIntrospection = BeanIntrospector.SHARED.getIntrospection(SampleRecord.class);
        // Warm up caches
        clIntrospector.findIntrospection(SamplePojo.class);
        stringProp = pojoIntrospection.getRequiredProperty("field5", Object.class);
        pojo = new SamplePojo("v0", "v1", 2, "v3", "v4", "v5", 6L, true, "v8", "v9");
        wrapper = BeanWrapper.getWrapper(pojo);
        map = new BeanIntrospectionMap<>(pojoIntrospection, pojo);

        pojoRefs = new AbstractInitializableBeanIntrospection.BeanPropertyRef[10];
        recordRefs = new AbstractInitializableBeanIntrospection.BeanPropertyRef[10];
        for (int i = 0; i < 10; i++) {
            Argument<Object> arg = (Argument<Object>) (Argument<?>) Argument.of(String.class, "field" + i);
            pojoRefs[i] = new AbstractInitializableBeanIntrospection.BeanPropertyRef<>(arg, i * 2, i * 2 + 1, -1, false, true);
            recordRefs[i] = new AbstractInitializableBeanIntrospection.BeanPropertyRef<>(arg, i, -1, -1, true, false);
        }
    }

    @Benchmark
    public Object findIntrospectionShared() {
        return BeanIntrospector.SHARED.findIntrospection(SamplePojo.class);
    }

    @Benchmark
    public Object findIntrospectionForClassLoader() {
        return clIntrospector.findIntrospection(SamplePojo.class);
    }

    @Benchmark
    public Object findIntrospectionsByPackage() {
        return BeanIntrospector.SHARED.findIntrospections(Introspected.class, "io.micronaut.core.beans", "io.micronaut.context");
    }

    @Benchmark
    public Object getReadProperty() {
        return pojoIntrospection.getReadProperty("field5");
    }

    @Benchmark
    public Object getWriteProperty() {
        return pojoIntrospection.getWriteProperty("field5");
    }

    @Benchmark
    public Object getPropertyNames() {
        return pojoIntrospection.getPropertyNames();
    }

    @Benchmark
    public Object propertyGetTypedSameType() {
        return stringProp.get(pojo, String.class);
    }

    @Benchmark
    public void propertyConvertAndSetSameType() {
        stringProp.convertAndSet(pojo, "updated");
    }

    @Benchmark
    public Object wrapperGetPropertyTyped() {
        return wrapper.getProperty("field5", String.class);
    }

    @Benchmark
    public int beanMapSizeContainsGet() {
        int r = map.size();
        if (map.containsKey("field5")) {
            Object v = map.get("field5");
            r += v != null ? v.hashCode() : 0;
        }
        return r;
    }

    @Benchmark
    public Object beanMapValues() {
        return map.values();
    }

    @Benchmark
    public void beanMapEntrySetIterate(Blackhole bh) {
        for (Map.Entry<String, Object> entry : map.entrySet()) {
            bh.consume(entry.getKey());
            bh.consume(entry.getValue());
        }
    }

    @Benchmark
    public Object introspectionConstructionPojo() {
        return new SyntheticIntrospection(SamplePojo.class, pojoRefs);
    }

    @Benchmark
    public Object introspectionConstructionRecord() {
        return new SyntheticIntrospection(SampleRecord.class, recordRefs);
    }

    @Benchmark
    public Object builderBuild() {
        return pojoIntrospection.builder()
            .with("field0", "a")
            .with("field1", "b")
            .with("field2", 42)
            .with("field3", "c")
            .with("field4", "d")
            .with("field5", "z")
            .with("field6", 6L)
            .with("field7", true)
            .with("field8", "e")
            .with("field9", "f")
            .build();
    }

    private static final class SyntheticIntrospection extends AbstractInitializableBeanIntrospection<Object> {
        @SuppressWarnings("unchecked")
        SyntheticIntrospection(Class<?> beanType, BeanPropertyRef<Object>[] refs) {
            super((Class<Object>) beanType, AnnotationMetadata.EMPTY_METADATA, AnnotationMetadata.EMPTY_METADATA,
                Argument.ZERO_ARGUMENTS, refs, null);
        }

        @Override
        public Object instantiate() {
            return new Object();
        }

        @Override
        protected java.lang.reflect.Method getTargetMethodByIndex(int index) {
            throw new UnsupportedOperationException();
        }
    }

    @Introspected
    public static class SamplePojo {
        private String field0;
        private String field1;
        private int field2;
        private String field3;
        private String field4;
        private String field5;
        private long field6;
        private boolean field7;
        private String field8;
        private String field9;

        public SamplePojo() {
        }

        public SamplePojo(String field0, String field1, int field2, String field3, String field4,
                          String field5, long field6, boolean field7, String field8, String field9) {
            this.field0 = field0;
            this.field1 = field1;
            this.field2 = field2;
            this.field3 = field3;
            this.field4 = field4;
            this.field5 = field5;
            this.field6 = field6;
            this.field7 = field7;
            this.field8 = field8;
            this.field9 = field9;
        }

        public String getField0() { return field0; }
        public void setField0(String field0) { this.field0 = field0; }
        public String getField1() { return field1; }
        public void setField1(String field1) { this.field1 = field1; }
        public int getField2() { return field2; }
        public void setField2(int field2) { this.field2 = field2; }
        public String getField3() { return field3; }
        public void setField3(String field3) { this.field3 = field3; }
        public String getField4() { return field4; }
        public void setField4(String field4) { this.field4 = field4; }
        public String getField5() { return field5; }
        public void setField5(String field5) { this.field5 = field5; }
        public long getField6() { return field6; }
        public void setField6(long field6) { this.field6 = field6; }
        public boolean isField7() { return field7; }
        public void setField7(boolean field7) { this.field7 = field7; }
        public String getField8() { return field8; }
        public void setField8(String field8) { this.field8 = field8; }
        public String getField9() { return field9; }
        public void setField9(String field9) { this.field9 = field9; }
    }

    @Introspected
    public record SampleRecord(
        String field0, String field1, int field2, String field3, String field4,
        String field5, long field6, boolean field7, String field8, String field9
    ) {
    }
}
