/*
 * Copyright 2017-2021 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.jackson.databind;

import com.fasterxml.jackson.annotation.JsonView;
import io.micronaut.context.annotation.BootstrapContextCompatible;
import io.micronaut.context.annotation.Value;
import io.micronaut.core.annotation.AnnotationMetadata;
import io.micronaut.core.annotation.Internal;
import io.micronaut.core.io.buffer.ByteBuffer;
import io.micronaut.core.io.buffer.ReadBuffer;
import io.micronaut.core.reflect.InstantiationUtils;
import io.micronaut.core.type.Argument;
import io.micronaut.jackson.JacksonConfiguration;
import io.micronaut.jackson.ObjectMapperFactory;
import io.micronaut.jackson.codec.JacksonFeatures;
import io.micronaut.jackson.core.parser.JacksonCoreParserFactory;
import io.micronaut.jackson.core.parser.JacksonCoreProcessor;
import io.micronaut.jackson.core.tree.JsonNodeTreeCodec;
import io.micronaut.jackson.core.tree.TreeGenerator;
import io.micronaut.jackson.serialize.JsonNodeDeserializer;
import io.micronaut.jackson.serialize.JsonNodeSerializer;
import io.micronaut.json.JsonFeatures;
import io.micronaut.json.JsonMapper;
import io.micronaut.json.JsonStreamConfig;
import io.micronaut.json.JsonStreamWriter;
import io.micronaut.json.JsonSyntaxException;
import io.micronaut.json.JsonValueBatchReader;
import io.micronaut.json.bind.PropertyTypeResolver;
import io.micronaut.json.tree.JsonNode;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.jspecify.annotations.Nullable;
import org.reactivestreams.Processor;
import org.reactivestreams.Subscriber;
import tools.jackson.core.JacksonException;
import tools.jackson.core.JsonGenerator;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamReadConstraints;
import tools.jackson.core.TokenStreamFactory;
import tools.jackson.core.TokenStreamLocation;
import tools.jackson.core.exc.StreamReadException;
import tools.jackson.core.json.JsonFactory;
import tools.jackson.core.json.JsonReadFeature;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.JacksonModule;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.ObjectReader;
import tools.jackson.databind.ObjectWriter;
import tools.jackson.databind.PropertyName;
import tools.jackson.databind.cfg.MapperBuilder;
import tools.jackson.databind.deser.SettableBeanProperty;
import tools.jackson.databind.deser.bean.BeanDeserializerBase;
import tools.jackson.databind.introspect.AnnotatedMember;
import tools.jackson.databind.introspect.AnnotatedMethod;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * jackson-databind implementation of {@link JsonMapper}.
 *
 * @author Jonas Konrad
 * @since 3.1
 */
@Internal
@Singleton
@BootstrapContextCompatible
public final class JacksonDatabindMapper implements JsonMapper, PropertyTypeResolver {

    /**
     * Property used to specify whether JSON view is enabled.
     */
    public static final String PROPERTY_JSON_VIEW_ENABLED = "jackson.json-view.enabled";

    /**
     * Number of slots in the reader and writer caches. Must be a power of two. Each slot holds
     * the reader or writer for one type, selected by the type hash, so the caches never hold more
     * than this many entries regardless of how many distinct types are seen.
     */
    private static final int TYPE_CACHE_SIZE = 64;

    private final ObjectMapper objectMapper;
    private final JsonStreamConfig config;
    private final JsonNodeTreeCodec treeCodec;
    @Nullable
    private final ObjectReader specializedReader;
    /**
     * The cache entry of {@link #specializedReader}, which holds its batch reader once created,
     * shared with the general mapper and the other mappers specialized for the type; or
     * {@code null} for a reader that is not cached.
     */
    @Nullable
    private final Readers specializedReaders;
    /**
     * The reader of the values of a batch for a {@link #specializedReader} that has no cache
     * entry, created on first use.
     */
    @Nullable
    private BatchObjectReader specializedBatchReader;
    @Nullable
    private final ObjectWriter specializedWriter;
    private final @Nullable Writers specializedWriters;
    private @Nullable ObjectWriter specializedStreamWriter;
    private final boolean allowViews;
    /**
     * The factory of the parsers of a batch of array elements, which allows the outer array one
     * level of nesting more than the factory of the mapper, so that each element has the nesting
     * depth it has on its own; or {@code null} when the values of a batch are not read as they are
     * read one by one.
     *
     * @see #batchElementsFactory(ObjectMapper)
     */
    private final @Nullable JsonFactory batchElementsFactory;

    /**
     * Per-type caches, only allocated for a general mapper. A specialized mapper (one with a
     * {@link #specializedReader} and {@link #specializedWriter}) answers every lookup with those
     * two and never touches the caches, and one such mapper is created per route, so they are
     * {@code null} there.
     * <p>Plain arrays, accessed without synchronization: an entry is an immutable record, a
     * reference write is atomic, and a reader that sees a stale or missing entry only recomputes
     * a value that is equal to the cached one.
     */
    private final TypeCache<Readers> @Nullable [] cachedReaders;
    private final TypeCache<Writers> @Nullable [] cachedWriters;

    @Internal
    public JacksonDatabindMapper(ObjectMapper objectMapper) {
        this(objectMapper, false);
    }

    @Inject
    @Internal
    public JacksonDatabindMapper(ObjectMapper objectMapper, @Value("${" + JacksonDatabindMapper.PROPERTY_JSON_VIEW_ENABLED + ":false}") boolean allowViews) {
        this.objectMapper = objectMapper;
        this.allowViews = allowViews;
        this.config = JsonStreamConfig.DEFAULT
            .withUseBigDecimalForFloats(objectMapper.deserializationConfig().isEnabled(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS))
            .withUseBigIntegerForInts(objectMapper.deserializationConfig().isEnabled(DeserializationFeature.USE_BIG_INTEGER_FOR_INTS));
        this.treeCodec = JsonNodeTreeCodec.getInstance().withConfig(config);
        this.specializedReader = null;
        this.specializedReaders = null;
        this.specializedWriter = null;
        this.specializedWriters = null;
        this.batchElementsFactory = batchElementsFactory(objectMapper);
        this.cachedReaders = newCache();
        this.cachedWriters = newCache();
    }

    @Internal
    public JacksonDatabindMapper() {
        this(createDefaultMapper(), false);
    }

    private JacksonDatabindMapper(JacksonDatabindMapper from, Argument<?> type, boolean allowViews) {
        this.objectMapper = from.objectMapper;
        this.config = from.config;
        this.treeCodec = from.treeCodec;
        this.batchElementsFactory = from.batchElementsFactory;
        if (from.specializedReader != null) {
            // a mapper specialized again keeps its reader, as createReader answers with it
            this.specializedReader = from.specializedReader;
            this.specializedReaders = from.specializedReaders;
            this.specializedBatchReader = from.specializedBatchReader;
        } else {
            Readers readers = from.readers(type);
            this.specializedReader = readers.reader;
            this.specializedReaders = readers;
        }
        if (from.specializedWriter != null) {
            this.specializedWriter = from.specializedWriter;
            this.specializedWriters = from.specializedWriters;
            this.specializedStreamWriter = from.specializedStreamWriter;
        } else {
            Writers writers = from.writers(type);
            this.specializedWriter = writers.writer;
            this.specializedWriters = writers;
        }
        this.allowViews = allowViews;
        this.cachedReaders = null;
        this.cachedWriters = null;
    }

    private JacksonDatabindMapper(JacksonDatabindMapper from, ObjectReader reader, ObjectWriter writer) {
        this.objectMapper = from.objectMapper;
        this.config = from.config;
        this.treeCodec = from.treeCodec;
        this.batchElementsFactory = from.batchElementsFactory;
        this.specializedReader = reader;
        this.specializedReaders = null;
        this.specializedWriter = writer;
        this.specializedWriters = null;
        this.allowViews = from.allowViews;
        this.cachedReaders = null;
        this.cachedWriters = null;
    }

    private static ObjectMapper createDefaultMapper() {
        var objectMapperFactory = new ObjectMapperFactory();
        objectMapperFactory.setDeserializers(new JsonNodeDeserializer());
        objectMapperFactory.setSerializers(new JsonNodeSerializer());
        return objectMapperFactory.jsonMapperBuilder(null, null).build();
    }

    @Internal
    public ObjectMapper getObjectMapper() {
        return objectMapper;
    }

    @Override
    public @Nullable Argument<?> resolvePropertyType(Argument<?> type, String property) {
        try {
            // cached by the mapper, and only looked up: nothing is instantiated
            JavaType javaType = JacksonConfiguration.constructType(type, objectMapper.getTypeFactory());
            DeserializationContext context = objectMapper._deserializationContext();
            if (context.findNonContextualValueDeserializer(javaType) instanceof BeanDeserializerBase deserializer) {
                SettableBeanProperty beanProperty = deserializer.findProperty(PropertyName.construct(property));
                JavaType propertyType = beanProperty != null ? beanProperty.getType() : null;
                if (propertyType == null && deserializer.hasAnySetter()) {
                    propertyType = anySetterValueType(context, javaType);
                }
                return propertyType == null ? null : toArgument(propertyType, property);
            }
        } catch (JacksonException e) {
            // reported when the value is read
        }
        return null;
    }

    private static @Nullable JavaType anySetterValueType(DeserializationContext context, JavaType type) {
        AnnotatedMember anySetter = context.introspectBeanDescription(type, context.introspectClassAnnotations(type)).findAnySetterAccessor();
        if (anySetter instanceof AnnotatedMethod method) {
            return method.getParameterType(1);
        }
        // a field or a constructor parameter that is a map of the values
        return anySetter == null ? null : anySetter.getType().getContentType();
    }

    private static Argument<?> toArgument(JavaType type, String name) {
        var typeParameters = new Argument<?>[type.containedTypeCount()];
        for (int i = 0; i < typeParameters.length; i++) {
            typeParameters[i] = toArgument(type.containedType(i), type.getBindings().getBoundName(i));
        }
        return Argument.of(type.getRawClass(), name, typeParameters);
    }

    @Override
    public JsonMapper createSpecific(Argument<?> type) {
        if (allowViews) {
            Class<?> viewClass = type.getAnnotationMetadata().classValue(JsonView.class).orElse(null);
            if (viewClass != null) {
                // the reader needs the type, with the view, e.g. for a body read with a view; the
                // writer writes with the view whatever the type of the value
                return new JacksonDatabindMapper(this, createReader(type), objectMapper.writerWithView(viewClass));
            }
        }
        return new JacksonDatabindMapper(this, type, allowViews);
    }

    /**
     * Get the {@link ObjectReader} for the given type. Readers are cached per type (see
     * {@link TypeCache}); package-private for tests.
     *
     * @param type The type to read
     * @return The reader
     */
    ObjectReader createReader(Argument<?> type) {
        if (specializedReader != null) {
            return specializedReader;
        }
        return readers(type).reader;
    }

    /**
     * Get the {@link ObjectReader} of the values of a batch of the given type: the reader of the
     * type without {@link DeserializationFeature#FAIL_ON_TRAILING_TOKENS}, since the values of a
     * batch follow each other in one parser. Cached like {@link #createReader(Argument)}.
     *
     * @param type The type to read
     * @return The reader
     */
    BatchObjectReader createBatchObjectReader(Argument<?> type) {
        ObjectReader specialized = specializedReader;
        if (specialized != null) {
            Readers readers = specializedReaders;
            if (readers != null) {
                return readers.batchReader();
            }
            BatchObjectReader batch = specializedBatchReader;
            if (batch == null) {
                batch = new BatchObjectReader(specialized);
                specializedBatchReader = batch;
            }
            return batch;
        }
        return readers(type).batchReader();
    }

    private Readers readers(Argument<?> type) {
        TypeCache<Readers>[] readers = Objects.requireNonNull(this.cachedReaders);
        int typeHash = type.typeHashCode();
        int slot = slot(typeHash, null);
        TypeCache<Readers> cached = readers[slot];
        if (cached != null && cached.type == type) {
            return cached.cachedValue;
        }
        Class<?> view = viewOf(type);
        if (view != null) {
            slot = slot(typeHash, view);
            cached = readers[slot];
        }
        if (cached != null && cached.matches(type, view)) {
            return cached.cachedValue;
        }
        ObjectReader reader = objectMapper.readerFor(JacksonConfiguration.constructType(type, objectMapper.getTypeFactory()));
        if (view != null) {
            reader = reader.withView(view);
        }
        Readers created = new Readers(reader);
        readers[slot] = new TypeCache<>(type, view, created);
        return created;
    }

    /**
     * Get the {@link ObjectWriter} for the given type. Writers are cached per type (see
     * {@link TypeCache}); package-private for tests.
     *
     * @param type The type to write
     * @return The writer
     */
    ObjectWriter createWriter(Argument<?> type) {
        if (specializedWriter != null) {
            return specializedWriter;
        }
        return writers(type).writer;
    }

    private ObjectWriter createStreamObjectWriter(Argument<?> type) {
        ObjectWriter specialized = specializedWriter;
        if (specialized != null) {
            Writers writers = specializedWriters;
            if (writers != null) {
                return writers.streamWriter();
            }
            ObjectWriter stream = specializedStreamWriter;
            if (stream == null) {
                stream = specialized.withRootValueSeparator("");
                specializedStreamWriter = stream;
            }
            return stream;
        }
        return writers(type).streamWriter();
    }

    private Writers writers(Argument<?> type) {
        TypeCache<Writers>[] writers = Objects.requireNonNull(this.cachedWriters);
        int typeHash = type.typeHashCode();
        int slot = slot(typeHash, null);
        TypeCache<Writers> cached = writers[slot];
        if (cached != null && cached.type == type) {
            return cached.cachedValue;
        }
        Class<?> view = viewOf(type);
        if (view != null) {
            slot = slot(typeHash, view);
            cached = writers[slot];
        }
        if (cached != null && cached.matches(type, view)) {
            return cached.cachedValue;
        }
        ObjectWriter writer = objectMapper.writerFor(JacksonConfiguration.constructType(type, objectMapper.getTypeFactory()));
        if (view != null) {
            writer = writer.withView(view);
        }
        Writers created = new Writers(writer);
        writers[slot] = new TypeCache<>(type, view, created);
        return created;
    }

    @Nullable
    private static Class<?> viewOf(Argument<?> type) {
        return type.getAnnotationMetadata().classValue(JsonView.class).orElse(null);
    }

    /**
     * Cache slot for a type. Arguments without a view use the slot of the type hash alone, so
     * the identity check in the callers can look there before resolving the view; arguments with
     * a view use a slot derived from both, so a viewed and an unviewed argument of the same type
     * do not evict each other.
     */
    /**
     * The cache slot an argument lands in; package-private for tests, which need to pick types
     * that do not collide.
     *
     * @param type The type
     * @return The slot
     */
    static int slotOf(Argument<?> type) {
        return slot(type.typeHashCode(), viewOf(type));
    }

    @SuppressWarnings("unchecked")
    private static <T> TypeCache<T>[] newCache() {
        return (TypeCache<T>[]) new TypeCache<?>[TYPE_CACHE_SIZE];
    }

    private static int slot(int typeHash, @Nullable Class<?> view) {
        int h = view == null ? typeHash : typeHash ^ (31 * view.hashCode());
        // spread the high bits, since typeHashCode of a simple class argument is 31 * (31 + identityHash)
        h ^= h >>> 16;
        return h & (TYPE_CACHE_SIZE - 1);
    }

    @Override
    @Nullable
    public <T> T readValueFromTree(JsonNode tree, Argument<T> type) throws IOException {
        return createReader(type).readValue(treeAsTokens(tree));
    }

    @Override
    public JsonNode writeValueToTree(@Nullable Object value) throws IOException {
        TreeGenerator treeGenerator = treeCodec.createTreeGenerator();
        objectMapper.writeValue(treeGenerator, value);
        return treeGenerator.getCompletedValue();
    }

    @Override
    public <T> JsonNode writeValueToTree(Argument<T> type, @Nullable T value) throws IOException {
        TreeGenerator treeGenerator = treeCodec.createTreeGenerator();
        createWriter(type).writeValue(treeGenerator, value);
        return treeGenerator.getCompletedValue();
    }

    @Override
    @Nullable
    public <T> T readValue(InputStream inputStream, Argument<T> type) throws IOException {
        try {
            return createReader(type).readValue(inputStream);
        } catch (StreamReadException pe) {
            throw new JsonSyntaxException(pe);
        }
    }

    @Override
    @Nullable
    public <T> T readValue(byte[] byteArray, Argument<T> type) throws IOException {
        try {
            return createReader(type).readValue(byteArray);
        } catch (StreamReadException pe) {
            throw new JsonSyntaxException(pe);
        }
    }

    @Override
    @Nullable
    public <T> T readValue(ByteBuffer<?> byteBuffer, Argument<T> type) throws IOException {
        try (JsonParser parser = JacksonCoreParserFactory.createJsonParser((JsonFactory) objectMapper.tokenStreamFactory(), objectMapper._deserializationContext(), byteBuffer)) {
            return createReader(type).readValue(parser);
        } catch (StreamReadException pe) {
            throw new JsonSyntaxException(pe);
        }
    }

    @Override
    @Nullable
    public <T> T readValue(ReadBuffer readBuffer, Argument<T> type) throws IOException {
        try {
            ObjectReader reader = createReader(type);
            Optional<T> direct = readBuffer.useFastHeapBuffer(bb -> Optional.ofNullable(reader.readValue(bb.array(), bb.arrayOffset() + bb.position(), bb.remaining())));
            //noinspection OptionalAssignedToNull (intentional)
            if (direct != null) {
                return direct.orElse(null);
            }

            return reader.readValue(readBuffer.toInputStream());
        } catch (StreamReadException pe) {
            throw new JsonSyntaxException(pe);
        }
    }

    @Override
    public boolean supportsBatchReading() {
        return batchElementsFactory != null;
    }

    /**
     * The factory of the parsers of a batch of array elements, if one parser over the values of a
     * batch reads them as a parser per value does. A limit of the tokens or of the length of a
     * document would count all the values of a batch together. The readers check the first bytes
     * of each value separately for a 0x00 byte (JsonCounter), which a parser of a whole batch
     * only refuses at the start of a later value as long as a string may not hold it unescaped.
     * The readers split the input into values by standard JSON: a read feature that extends the
     * syntax, e.g. single quoted strings or comments, could have a parser of a whole batch join
     * or split the values otherwise. An input decorator would see one stream of the whole batch
     * instead of each value. And the array around the elements of a batch is one more level of
     * nesting.
     *
     * @param objectMapper The object mapper
     * @return The factory, or {@code null} if batch reading would read the values otherwise
     */
    private static @Nullable JsonFactory batchElementsFactory(ObjectMapper objectMapper) {
        TokenStreamFactory factory = objectMapper.tokenStreamFactory();
        if (factory.getClass() != JsonFactory.class) {
            // a subclass may create other parsers than the factory rebuilt below
            return null;
        }
        JsonFactory jsonFactory = (JsonFactory) factory;
        StreamReadConstraints constraints = jsonFactory.streamReadConstraints();
        if (constraints.hasMaxTokenCount()
            || constraints.hasMaxDocumentLength()
            || constraints.getMaxNestingDepth() == Integer.MAX_VALUE
            || jsonFactory.getInputDecorator() != null) {
            return null;
        }
        // every read feature is off by default
        DeserializationConfig deserializationConfig = objectMapper.deserializationConfig();
        for (JsonReadFeature feature : JsonReadFeature.values()) {
            if (jsonFactory.isEnabled(feature) || deserializationConfig.hasFormatFeature(feature)) {
                return null;
            }
        }
        return jsonFactory.rebuild()
            .streamReadConstraints(constraints.rebuild().maxNestingDepth(constraints.getMaxNestingDepth() + 1).build())
            .build();
    }

    @Override
    public <T> JsonValueBatchReader<T> createBatchReader(byte[] bytes, int offset, int length, boolean arrayElements, boolean enclosed, Argument<T> type) throws IOException {
        if (batchElementsFactory == null) {
            throw new UnsupportedOperationException("Batch reading is not supported by the settings of this mapper");
        }
        BatchObjectReader reader = createBatchObjectReader(type);
        // the parser is created here rather than by ObjectReader.readValues: a parser that
        // Jackson manages has a leading array taken as a wrapper of the values, so a JSON stream
        // whose first value is an array would be read as the elements of that array
        BatchObjectReader.ElementContext context = reader.newElementContext();
        JsonParser parser;
        try {
            parser = arrayElements
                ? arrayParser(context, bytes, offset, length, enclosed)
                : reader.createParser(context, bytes, offset, length);
        } catch (StreamReadException pe) {
            throw new JsonSyntaxException(pe);
        }
        try {
            if (arrayElements && parser.nextToken() != JsonToken.START_ARRAY) {
                throw new IOException("Expected START_ARRAY token");
            }
            return new ParserBatchReader<>(reader, context, parser, arrayElements);
        } catch (StreamReadException pe) {
            parser.close();
            throw new JsonSyntaxException(pe);
        } catch (IOException | RuntimeException | Error e) {
            parser.close();
            throw e;
        }
    }

    /**
     * The parser of the elements of a batch of array elements. When the brackets of the array
     * enclose the batch, the parser reads the bytes in place, else it reads them with brackets
     * added around. The bytes around a batch that is not enclosed are not read: they may be bytes
     * of other buffers. The parser is created by {@link #batchElementsFactory}: the array is one
     * level of nesting more than an element has on its own.
     */
    private JsonParser arrayParser(BatchObjectReader.ElementContext context, byte[] bytes, int offset, int length, boolean enclosed) {
        JsonFactory factory = Objects.requireNonNull(batchElementsFactory);
        if (enclosed) {
            return factory.createParser(context, bytes, offset - 1, length + 2);
        }
        return factory.createParser(context, new ArrayWrappedInputStream(bytes, offset, length));
    }

    @Override
    public void writeValue(OutputStream outputStream, @Nullable Object object) throws IOException {
        if (specializedWriter != null) {
            specializedWriter.writeValue(outputStream, object);
        } else {
            objectMapper.writeValue(outputStream, object);
        }
    }

    @Override
    public <T> void writeValue(OutputStream outputStream, Argument<T> type, @Nullable T object) throws IOException {
        createWriter(type).writeValue(outputStream, object);
    }

    @Override
    public <T> JsonStreamWriter<T> createStreamWriter(OutputStream outputStream, Argument<T> type) throws IOException {
        // the generator, with its output buffer, is created once for all values. A generator
        // puts a space between root values by default; the caller frames the values, so nothing
        // goes between them
        return new GeneratorStreamWriter<>(createStreamObjectWriter(type), outputStream);
    }

    @Override
    public byte[] writeValueAsBytes(@Nullable Object object) throws IOException {
        if (specializedWriter != null) {
            return specializedWriter.writeValueAsBytes(object);
        }
        return objectMapper.writeValueAsBytes(object);
    }

    @Override
    public <T> byte[] writeValueAsBytes(Argument<T> type, @Nullable T object) throws IOException {
        return createWriter(type).writeValueAsBytes(object);
    }

    @Override
    public void updateValueFromTree(Object value, JsonNode tree) throws IOException {
        objectMapper.readerForUpdating(value).readValue(treeAsTokens(tree));
    }

    @Override
    public JsonMapper cloneWithFeatures(JsonFeatures features) {
        JacksonFeatures jacksonFeatures = (JacksonFeatures) features;

        MapperBuilder<?, ?> builder = objectMapper.rebuild();
        jacksonFeatures.getDeserializationFeatures().forEach(builder::configure);
        jacksonFeatures.getSerializationFeatures().forEach(builder::configure);
        for (Class<? extends JacksonModule> moduleClass : jacksonFeatures.getAdditionalModules()) {
            builder.addModule(InstantiationUtils.instantiate(moduleClass));
        }

        return new JacksonDatabindMapper(builder.build(), allowViews);
    }

    @Override
    public JsonMapper cloneWithViewClass(Class<?> viewClass) {
        ObjectReader reader = objectMapper.readerWithView(viewClass);
        ObjectWriter writer = objectMapper.writerWithView(viewClass);

        return new JacksonDatabindMapper(this, reader, writer);
    }

    @Override
    public JsonStreamConfig getStreamConfig() {
        return config;
    }

    @Override
    public Processor<byte[], JsonNode> createReactiveParser(Consumer<Processor<byte[], JsonNode>> onSubscribe, boolean streamArray) {
        return new JacksonCoreProcessor(streamArray, objectMapper.tokenStreamFactory(), config) {
            @Override
            public void subscribe(Subscriber<? super JsonNode> downstreamSubscriber) {
                onSubscribe.accept(this);
                super.subscribe(downstreamSubscriber);
            }
        };
    }

    @Override
    public Optional<JsonFeatures> detectFeatures(AnnotationMetadata annotations) {
        return Optional.ofNullable(annotations.getAnnotation(io.micronaut.jackson.annotation.JacksonFeatures.class))
            .map(JacksonFeatures::fromAnnotation);
    }

    private JsonParser treeAsTokens(JsonNode tree) {
        DeserializationContext context = objectMapper._deserializationContext(); // Not supposed to be used technically
        return treeCodec.treeAsTokens(tree, context);
    }

    /**
     * The reader of a type, and the reader of the values of a batch of it, created on first use.
     * Written without synchronization: the readers are immutable, and a thread that sees no batch
     * reader yet creates one that is equal.
     */
    private static final class Readers {
        final ObjectReader reader;
        @Nullable
        private BatchObjectReader batchReader;

        Readers(ObjectReader reader) {
            this.reader = reader;
        }

        BatchObjectReader batchReader() {
            BatchObjectReader batch = batchReader;
            if (batch == null) {
                batch = new BatchObjectReader(reader);
                batchReader = batch;
            }
            return batch;
        }
    }

    /**
     * The writer of a type, and the root-separator-free writer for streaming pieces, created on
     * first use. Written without synchronization: the writers are immutable.
     */
    private static final class Writers {
        final ObjectWriter writer;
        @Nullable
        private ObjectWriter streamWriter;

        Writers(ObjectWriter writer) {
            this.writer = writer;
        }

        ObjectWriter streamWriter() {
            ObjectWriter stream = streamWriter;
            if (stream == null) {
                stream = writer.withRootValueSeparator("");
                streamWriter = stream;
            }
            return stream;
        }
    }

    /**
     * One entry of the per-type reader or writer cache. The reader or writer for a type depends
     * on the type (including its type arguments) and on the {@link JsonView} class on the
     * argument, so an entry matches an argument that has the same type and the same view; the
     * {@link Argument} instance need not be the same, which matters for arguments created per
     * request with {@link Argument#ofInstance(Object)}.
     *
     * <p>The caches are fixed-size arrays indexed by type hash. A type whose slot is taken by
     * another type simply replaces that entry, so the cache never grows past its size and a
     * lookup never allocates.
     *
     * @param type        The argument the value was created for
     * @param view        The {@link JsonView} class of {@code type}, or {@code null}
     * @param cachedValue The reader or writer
     * @param <T>         The value type
     */
    private record TypeCache<T>(Argument<?> type, @Nullable Class<?> view, T cachedValue) {
        boolean matches(Argument<?> type, @Nullable Class<?> view) {
            return this.view == view && this.type.equalsType(type);
        }
    }

    /**
     * A stream writer that owns one generator, and closes it with the stream.
     *
     * @param <T> The value type
     */
    private static final class GeneratorStreamWriter<T> implements JsonStreamWriter<T> {
        private final ObjectWriter writer;
        private final OutputStream outputStream;
        private final JsonGenerator generator;

        GeneratorStreamWriter(ObjectWriter writer, OutputStream outputStream) throws IOException {
            this.writer = writer;
            this.outputStream = outputStream;
            this.generator = writer.createGenerator(outputStream);
        }

        @Override
        public void write(@Nullable T value) throws IOException {
            // each value is serialized in a context of its own, as writeValue does: the
            // values are decoded independently, so the object ids seen while writing one
            // value (JsonIdentityInfo) must not carry over to the next
            writer.writeValue(generator, value);
            // the generator buffers its output, and FLUSH_AFTER_WRITE_VALUE may be disabled
            generator.flush();
        }

        @Override
        public void close() throws IOException {
            try {
                generator.close();
            } finally {
                outputStream.close();
            }
        }
    }

    /**
     * Reads the values of a batch from one parser. Each value is decoded as a value that is read
     * on its own ({@link BatchObjectReader#readElement}): with its own deserialization context,
     * which the parser delegates to, so object ids don't carry over from one value to the next,
     * and with the handling of the root value, e.g.
     * {@link DeserializationFeature#UNWRAP_ROOT_VALUE}.
     *
     * @param <T> The value type
     */
    private static final class ParserBatchReader<T> implements JsonValueBatchReader<T> {
        private final BatchObjectReader reader;
        private final BatchObjectReader.ElementContext context;
        private final JsonParser parser;
        private final boolean arrayElements;
        /**
         * Whether the parser points at the first token of the next value.
         */
        private boolean atValue;
        private boolean done;
        /**
         * In a JSON stream, the offset of the end of the last value if it was {@code true},
         * {@code false} or {@code null}, else {@code -1}.
         */
        private long keywordEnd = -1;

        ParserBatchReader(BatchObjectReader reader, BatchObjectReader.ElementContext context, JsonParser parser, boolean arrayElements) {
            this.reader = reader;
            this.context = context;
            this.parser = parser;
            this.arrayElements = arrayElements;
        }

        /**
         * Move the parser to the first token of the next value.
         *
         * @return Whether there is a next value
         * @throws JsonSyntaxException If a value follows a top-level keyword without whitespace
         */
        private boolean advance() throws JsonSyntaxException {
            if (atValue) {
                return true;
            }
            if (done) {
                return false;
            }
            JsonToken token = parser.nextToken();
            if (token == null || arrayElements && token == JsonToken.END_ARRAY) {
                done = true;
                return false;
            }
            if (!arrayElements) {
                checkSeparated(token);
            }
            atValue = true;
            return true;
        }

        /**
         * The readers that split a JSON stream into values (JsonCounter) need whitespace after a
         * top-level scalar. A parser checks it after a number itself, but takes a keyword as
         * ended by any byte that cannot continue it, e.g. {@code true"false"} as two values.
         */
        private void checkSeparated(JsonToken token) throws JsonSyntaxException {
            int keywordLength = switch (token) {
                case VALUE_TRUE, VALUE_NULL -> 4;
                case VALUE_FALSE -> 5;
                default -> 0;
            };
            if (keywordEnd < 0 && keywordLength == 0) {
                // the location is only needed around a keyword, and is allocated
                return;
            }
            long start = tokenStart();
            if (keywordEnd >= 0 && start == keywordEnd) {
                throw new JsonSyntaxException("After top-level scalars, there must be whitespace before the next node");
            }
            keywordEnd = keywordLength == 0 || start < 0 ? -1 : start + keywordLength;
        }

        /**
         * @return The offset of the current token in the bytes, or in the characters of a parser
         * that decodes the bytes to characters, e.g. without canonicalized property names: those
         * are bytes in a keyword
         */
        private long tokenStart() {
            TokenStreamLocation location = parser.currentTokenLocation();
            long start = location.getByteOffset();
            return start < 0 ? location.getCharOffset() : start;
        }

        @Override
        public boolean hasNext() throws IOException {
            try {
                return advance();
            } catch (StreamReadException pe) {
                throw new JsonSyntaxException(pe);
            }
        }

        @Override
        public @Nullable T next() throws IOException {
            try {
                if (!advance()) {
                    return null;
                }
                atValue = false;
                return reader.readElement(parser, context);
            } catch (StreamReadException pe) {
                throw new JsonSyntaxException(pe);
            }
        }

        @Override
        public void skip() throws IOException {
            try {
                if (advance()) {
                    atValue = false;
                    // a parser decodes a string when it is asked for, and skipChildren only skips
                    // the tokens of an object or an array
                    parser.finishToken();
                    parser.skipChildren();
                }
            } catch (StreamReadException pe) {
                throw new JsonSyntaxException(pe);
            }
        }

        @Override
        public void close() {
            parser.close();
        }
    }

    /**
     * Lightweight {@link InputStream} that presents {@code '[' + bytes[offset..offset+length] + ']'}
     * without copying the underlying slice, allowing a single Jackson parser to decode a batch of
     * comma-separated JSON array elements.
     */
    private static final class ArrayWrappedInputStream extends InputStream {
        private final byte[] bytes;
        private int pos;
        private final int end;
        private int stage; // 0 = '[', 1 = bytes, 2 = ']', 3 = EOF

        ArrayWrappedInputStream(byte[] bytes, int offset, int length) {
            this.bytes = bytes;
            this.pos = offset;
            this.end = offset + length;
        }

        @Override
        public int read() {
            if (stage == 0) {
                stage = 1;
                return '[';
            }
            if (stage == 1) {
                if (pos < end) {
                    return bytes[pos++] & 0xFF;
                }
                stage = 3;
                return ']';
            }
            if (stage == 2) {
                stage = 3;
                return ']';
            }
            return -1;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (len == 0) {
                return 0;
            }
            if (stage == 3) {
                return -1;
            }
            int written = 0;
            if (stage == 0) {
                b[off++] = '[';
                len--;
                written++;
                stage = 1;
            }
            if (stage == 1 && len > 0) {
                int remaining = end - pos;
                if (remaining > 0) {
                    int n = Math.min(remaining, len);
                    System.arraycopy(bytes, pos, b, off, n);
                    pos += n;
                    off += n;
                    len -= n;
                    written += n;
                }
                if (pos >= end) {
                    stage = 2;
                }
            }
            if (stage == 2 && len > 0) {
                b[off] = ']';
                written++;
                stage = 3;
            }
            return written;
        }
    }
}
