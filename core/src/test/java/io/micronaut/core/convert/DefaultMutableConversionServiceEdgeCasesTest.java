package io.micronaut.core.convert;

import io.micronaut.core.type.Argument;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.time.Instant;
import java.time.temporal.TemporalAccessor;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DefaultMutableConversionServiceEdgeCasesTest {

    record CustomTimestamp(long epochSecond) {
    }

    static class BaseSource {
    }

    static final class SubSource extends BaseSource {
    }

    record CustomTarget(String label) {
    }

    @Test
    void commonTypeHierarchyIncludesInterfacesSuchAsTemporalAccessor() {
        DefaultMutableConversionService service = new DefaultMutableConversionService();
        service.addConverter(TemporalAccessor.class, CustomTimestamp.class,
            (TemporalAccessor source, Class<CustomTimestamp> targetType, ConversionContext context) ->
                Optional.of(new CustomTimestamp(Instant.from(source).getEpochSecond())));

        Instant now = Instant.ofEpochSecond(1_700_000_000L);
        Optional<CustomTimestamp> converted = service.convert(now, CustomTimestamp.class);
        assertTrue(converted.isPresent());
        assertEquals(1_700_000_000L, converted.get().epochSecond());
    }

    @Test
    void charSequenceToIterableSupportsAllSupertypesOfString() {
        DefaultMutableConversionService service = new DefaultMutableConversionService();

        Optional<List<Serializable>> serializableList = service.convert(
            "a,b,c",
            Argument.listOf(Serializable.class)
        );
        assertTrue(serializableList.isPresent());
        assertEquals(List.of("a", "b", "c"), serializableList.get());

        Optional<Set<Serializable>> serializableSet = service.convert(
            "x,y",
            Argument.setOf(Serializable.class)
        );
        assertTrue(serializableSet.isPresent());
        assertEquals(Set.of("x", "y"), serializableSet.get());
    }

    @Test
    void batchRegistrarInvalidatesCacheWhenEarlierRegistrarQueriedIt() {
        DefaultMutableConversionService service = new DefaultMutableConversionService();
        boolean[] beforeRegistration = new boolean[1];
        boolean[] afterRegistration = new boolean[1];

        TypeConverterRegistrar probingRegistrar = cs -> beforeRegistration[0] = cs.canConvert(SubSource.class, CustomTarget.class);
        TypeConverterRegistrar registeringRegistrar = cs -> {
            cs.addConverter(BaseSource.class, CustomTarget.class, source -> new CustomTarget("from-base"));
            afterRegistration[0] = cs.canConvert(SubSource.class, CustomTarget.class);
        };

        service.registerInternalTypeConverters(List.of(probingRegistrar, registeringRegistrar));

        assertFalse(beforeRegistration[0]);
        assertTrue(afterRegistration[0]);
        assertTrue(service.canConvert(SubSource.class, CustomTarget.class));
        assertEquals("from-base", service.convert(new SubSource(), CustomTarget.class).orElseThrow().label());
    }

    @Test
    void retainedResolvedConverterSeesConverterReplacedInBatch() {
        DefaultMutableConversionService service = new DefaultMutableConversionService();
        service.addInternalConverter(BaseSource.class, CustomTarget.class, source -> new CustomTarget("old"));
        TypeConverter<BaseSource, CustomTarget> resolved = service.resolveConverter(BaseSource.class, Argument.of(CustomTarget.class));
        assertEquals("old", resolved.convert(new BaseSource(), CustomTarget.class).orElseThrow().label());
        assertTrue(service.converterCache.isEmpty(), "the exact internal match is not expected to be cached");

        boolean[] seenDuringBatch = new boolean[1];
        service.registerInternalTypeConverters(List.of(cs -> {
            cs.addConverter(BaseSource.class, CustomTarget.class, source -> new CustomTarget("new"));
            seenDuringBatch[0] = "new".equals(resolved.convert(new BaseSource(), CustomTarget.class).orElseThrow().label());
        }));

        assertTrue(seenDuringBatch[0]);
        assertEquals("new", resolved.convert(new BaseSource(), CustomTarget.class).orElseThrow().label());
    }

    @Test
    void evictingUnformattedCacheRemovesEmptySourceEntries() {
        DefaultMutableConversionService fresh = new DefaultMutableConversionService();
        DefaultMutableConversionService.ConverterCache freshCache = fresh.converterCache;
        Class<?>[] sources = {
            Object.class, String.class, Integer.class, Long.class, Double.class, Float.class, Short.class, Byte.class,
            Boolean.class, Character.class, Number.class, CharSequence.class, Comparable.class, Serializable.class,
            Runnable.class, AutoCloseable.class, Iterable.class, java.util.Collection.class, List.class, Set.class,
            java.util.Map.class, java.util.Queue.class, java.util.Deque.class, java.util.ArrayList.class,
            java.util.LinkedList.class, java.util.HashSet.class, java.util.LinkedHashSet.class, java.util.TreeSet.class,
            java.util.HashMap.class, java.util.LinkedHashMap.class, java.util.TreeMap.class, java.util.Properties.class,
            java.util.Date.class, java.util.UUID.class, java.util.Locale.class, java.util.Currency.class,
            java.util.TimeZone.class, java.util.Optional.class, java.util.OptionalInt.class, java.util.OptionalLong.class,
            java.time.Instant.class, java.time.Duration.class, java.time.LocalDate.class, java.time.LocalDateTime.class,
            java.time.LocalTime.class, java.time.ZonedDateTime.class, java.time.OffsetDateTime.class, java.time.Period.class,
            java.net.URI.class, java.net.URL.class, java.io.File.class, java.nio.file.Path.class,
            java.math.BigInteger.class, java.math.BigDecimal.class, java.nio.ByteBuffer.class, java.nio.charset.Charset.class,
            java.io.InputStream.class, java.io.OutputStream.class, java.io.Reader.class, java.io.Writer.class,
            Exception.class, RuntimeException.class, Error.class, Throwable.class, Thread.class, Class.class,
            ClassLoader.class, Package.class, Void.class, Enum.class
        };
        // Insert 5 distinct targets per source (70 * 5 = 350 > 256) to trigger eviction and check outer map shrinks
        Class<?>[] targets = {CustomTarget.class, CustomTimestamp.class, BaseSource.class, SubSource.class, StringBuilder.class};
        for (Class<?> src : sources) {
            for (Class<?> tgt : targets) {
                freshCache.putUnformatted(src, tgt, DefaultMutableConversionService.UNCONVERTIBLE);
            }
        }
        assertTrue(freshCache.unformattedSourceCount() < sources.length,
            "Expected evicted source keys with empty target maps to be removed, count=" + freshCache.unformattedSourceCount());
    }

    @Test
    void argumentConversionContextCapturesDefaultLocaleEagerly() {
        Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.US);
            ArgumentConversionContext<String> context = ConversionContext.of(Argument.STRING);
            Locale initialLocale = context.getLocale();
            int initialHash = context.hashCode();
            assertEquals(Locale.US, initialLocale);

            Locale.setDefault(Locale.GERMANY);
            assertEquals(Locale.US, context.getLocale());
            assertEquals(initialHash, context.hashCode());
        } finally {
            Locale.setDefault(original);
        }
    }
}
