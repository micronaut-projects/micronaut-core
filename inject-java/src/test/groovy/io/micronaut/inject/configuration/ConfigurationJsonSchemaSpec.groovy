package io.micronaut.inject.configuration

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.annotation.processing.test.JavaParser
import org.intellij.lang.annotations.Language
import groovy.json.JsonSlurper

class ConfigurationJsonSchemaSpec extends AbstractTypeElementSpec {

    @Override
    protected JavaParser newJavaParser() {
        new JavaParser() {}
    }

    private static Map readSchema(String fqcn, String json) {
        new JsonSlurper().parseText(json) as Map
    }

    private static String readSchemaFile(AbstractTypeElementSpec self, String fqcn, @Language("java") String cls) {
        String path = "META-INF/micronaut-configuration-schemas/${fqcn}.json"
        return self.buildAndReadResourceAsString(path, cls)
    }

    void "test simple configuration properties schema"() {
        when:
        String schema = readSchemaFile(this, 'test.MyProps', '''
package test;

import io.micronaut.context.annotation.*;

/** My props */
@ConfigurationProperties("foo.bar")
class MyProps {
    private String host;
    private int port;

    public String getHost() { return host; }
    public void setHost(String host) { this.host = host; }

    public int getPort() { return port; }
    public void setPort(int port) { this.port = port; }
}
''')

        then:
        def m = readSchema('test.MyProps', schema)
        m.'$schema' == 'https://json-schema.org/draft/2020-12/schema'
        m.'$id' == 'urn:micronaut:config:test.MyProps'
        m.title == 'test.MyProps'
        m.'x-micronaut'.prefix == 'foo.bar'
        m.type == 'object'
        Map props = (Map) m.get('properties')
        ((Map) props.get('host')).get('type') == 'string'
        ((Map) props.get('port')).get('type') == 'integer'
    }

    void "test each property map schema with requires"() {
        when:
        String schema = readSchemaFile(this, 'test.Ds', '''
package test;
import io.micronaut.context.annotation.*;

@EachProperty("dataSources")
class Ds {
    private java.net.URI url;
    public java.net.URI getUrl() { return url; }
    public void setUrl(java.net.URI url) { this.url = url; }
}
''')

        then:
        def m = readSchema('test.Ds', schema)
        m.'x-micronaut'.kind == 'each-property'
        m.'x-micronaut'.container == 'map'
        m.'x-micronaut'.prefix == 'data-sources'
        m.type == 'object'
        m.minProperties == 1
        m.additionalProperties.'$ref' == '#/$defs/Entry'
        m.'$defs'.Entry.type == 'object'
        Map entryProps = (Map) ((Map) m.get('$defs')).get('Entry').get('properties')
        ((Map) entryProps.get('url')).get('format') == 'uri'
    }

    void "test each property list schema with requires"() {
        when:
        String schema = readSchemaFile(this, 'test.Buckets', '''
package test;
import io.micronaut.context.annotation.*;

@EachProperty(value = "buckets", list = true)
class Buckets {
    private String region;
    public String getRegion() { return region; }
    public void setRegion(String region) { this.region = region; }
}
''')

        then:
        def m = readSchema('test.Buckets', schema)
        m.'x-micronaut'.kind == 'each-property'
        m.'x-micronaut'.container == 'list'
        m.type == 'array'
        m.minItems == 1
        m.items.'$ref' == '#/$defs/Entry'
        Map entryProps2 = (Map) ((Map) m.get('$defs')).get('Entry').get('properties')
        ((Map) entryProps2.get('region')).get('type') == 'string'
    }

    void "test each property schema ignores inaccessible inherited explicit properties"() {
        when:
        String schema = readSchemaFile(this, 'test.Props', '''
package test;

import io.micronaut.context.annotation.EachProperty;
import io.micronaut.core.annotation.Introspected;

@EachProperty("props")
class Props extends ParentProps {
    private String name;

    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
}

class ParentProps {
    @Introspected.Property(accessKind = Introspected.Property.Access.READ)
    protected String inaccessible;
}
''')

        then:
        def m = readSchema('test.Props', schema)
        Map entry = ((Map) m.get('$defs')).get('Entry')
        Map properties = entry.get('properties')
        properties.get('name').type == 'string'
    }

    void "test nested configuration properties produce separate schema files"() {
        when:
        String schemaOuter = readSchemaFile(this, 'test.Outer', '''
package test;
import io.micronaut.context.annotation.*;

@ConfigurationProperties("outer")
class Outer {
  Inner inner = new Inner();
  @ConfigurationProperties("inner")
  public static class Inner {
    private boolean enabled;
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
  }
}
''')
        String schemaInner = readSchemaFile(this, 'test.Outer$Inner', '''
package test;
import io.micronaut.context.annotation.*;

@ConfigurationProperties("outer")
class Outer {
  Inner inner = new Inner();
  @ConfigurationProperties("inner")
  public static class Inner {
    private boolean enabled;
    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
  }
}
''')
        then:
        def outer = readSchema('test.Outer', schemaOuter)
        outer.'x-micronaut'.prefix == 'outer'
        outer.type == 'object'
        def inner = readSchema('test.Outer$Inner', schemaInner)
        inner.'x-micronaut'.prefix == 'outer.inner'
        inner.type == 'object'
        Map iprops = (Map) inner.get('properties')
        ((Map) iprops.get('enabled')).get('type') == 'boolean'
    }

    void "test readable bytes properties accept byte sizes"() {
        when:
        String schema = readSchemaFile(this, 'test.Sizes', '''
package test;
import io.micronaut.context.annotation.*;
import io.micronaut.core.convert.format.ReadableBytes;

@ConfigurationProperties("sizes")
class Sizes {
  private long maxRequestSize;
  @ReadableBytes
  private Integer maxContentLength;
  private int chunkSize;
  private long plain;
  public long getMaxRequestSize(){return maxRequestSize;}
  public void setMaxRequestSize(@ReadableBytes long v){this.maxRequestSize=v;}
  public Integer getMaxContentLength(){return maxContentLength;}
  public void setMaxContentLength(Integer v){this.maxContentLength=v;}
  @ReadableBytes
  public int getChunkSize(){return chunkSize;}
  public void setChunkSize(int v){this.chunkSize=v;}
  public long getPlain(){return plain;}
  public void setPlain(long v){this.plain=v;}
}
''')
        then:
        def properties = readSchema('test.Sizes', schema).get('properties')
        for (String name : ['max-request-size', 'max-content-length', 'chunk-size']) {
            assert properties[name]['type'] == ['integer', 'string']
            assert properties[name]['format'] == 'readable-bytes'
            assert properties[name]['pattern'] == '^[+-]?[0-9]+([kKmMgG][bB])?$'
        }
        properties['plain']['type'] == 'integer'
        properties['plain']['format'] == null
        ['6MB', '512kb', '1Gb', '1024', '-1'].every { it ==~ properties['max-request-size']['pattern'] }
        !['6 MB', '6TB', '6.5MB', 'MB'].any { it ==~ properties['max-request-size']['pattern'] }
    }

    void "test readable bytes constructor parameters accept byte sizes"() {
        when:
        String schema = readSchemaFile(this, 'test.ImmutableSizes', '''
package test;
import io.micronaut.context.annotation.*;
import io.micronaut.core.convert.format.ReadableBytes;

@ConfigurationProperties("sizes")
class ImmutableSizes {
  private final long maxSize;
  private final long plain;
  @ConfigurationInject
  ImmutableSizes(@ReadableBytes long maxSize, long plain) { this.maxSize = maxSize; this.plain = plain; }
  public long getMaxSize(){return maxSize;}
  public long getPlain(){return plain;}
}
''')
        then:
        def properties = readSchema('test.ImmutableSizes', schema).get('properties')
        properties['max-size']['type'] == ['integer', 'string']
        properties['max-size']['format'] == 'readable-bytes'
        properties['plain']['type'] == 'integer'
        properties['plain']['format'] == null
    }

    void "test readable bytes properties ignore the digits pattern"() {
        when:
        String schema = readSchemaFile(this, 'test.DigitSizes', '''
package test;
import io.micronaut.context.annotation.*;
import io.micronaut.core.convert.format.ReadableBytes;
import jakarta.validation.constraints.Digits;

@ConfigurationProperties("sizes")
class DigitSizes {
  @Digits(integer = 7, fraction = 0)
  private long maxSize;
  public long getMaxSize(){return maxSize;}
  public void setMaxSize(@ReadableBytes long v){this.maxSize=v;}
}
''')
        then:
        schema.count('"pattern"') == 1
        def properties = readSchema('test.DigitSizes', schema).get('properties')
        properties['max-size']['format'] == 'readable-bytes'
        properties['max-size']['pattern'] == '^[+-]?[0-9]+([kKmMgG][bB])?$'
        '1KB' ==~ properties['max-size']['pattern']
    }

    void "test common java types mapping"() {
        when:
        String schema = readSchemaFile(this, 'test.Types', '''
package test;
import io.micronaut.context.annotation.*;
import java.net.URI;
import java.time.Duration;
import java.util.*;

@ConfigurationProperties("types")
class Types {
  private String s; private int i; private long l; private double d; private boolean b;
  private URI uri; private Duration dur; private Optional<Integer> opt;
  private java.util.List<String> names; private java.util.Map<String,String> labels;
  private Color color;
  public String getS(){return s;} public void setS(String s){this.s=s;}
  public int getI(){return i;} public void setI(int v){this.i=v;}
  public long getL(){return l;} public void setL(long v){this.l=v;}
  public double getD(){return d;} public void setD(double v){this.d=v;}
  public boolean isB(){return b;} public void setB(boolean v){this.b=v;}
  public URI getUri(){return uri;} public void setUri(URI u){this.uri=u;}
  public Duration getDur(){return dur;} public void setDur(Duration u){this.dur=u;}
  public Optional<Integer> getOpt(){return opt;} public void setOpt(Optional<Integer> o){this.opt=o;}
  public java.util.List<String> getNames(){return names;} public void setNames(java.util.List<String> n){this.names=n;}
  public java.util.Map<String,String> getLabels(){return labels;} public void setLabels(java.util.Map<String,String> m){this.labels=m;}
  public Color getColor(){return color;} public void setColor(Color c){this.color=c;}
  public static enum Color { RED, GREEN, BLUE }
}
''')
        then:
        def m = readSchema('test.Types', schema)
        m.'x-micronaut'.prefix == 'types'

        def properties = m.get('properties')
        properties['s']['type'] == 'string'
        properties['i']['type'] == 'integer'
        properties['l']['type'] == 'integer'
        properties['d']['type'] == 'number'
        properties['b']['type'] == 'boolean'
        properties['uri']['format'] == 'uri'
        properties['dur']['format'] == 'duration'
        properties['names']['type'] == 'array'
        properties['names']['items']['type'] == 'string'
        properties['labels']['type'] == 'object'
        properties['labels']['additionalProperties']['type'] == 'string'
        properties['color']['type'] == 'string'
        properties['color']['enum'] == ['RED', 'GREEN', 'BLUE']
    }

    void "test map and list properties of a configuration builder are an object and an array"() {
        when:
        // like graalpy.engine.options, set through Engine.Builder#options(Map) by a @ConfigurationBuilder
        String schema = readSchemaFile(this, 'test.EngineProps', '''
package test;

import io.micronaut.context.annotation.*;
import java.util.List;
import java.util.Map;

@ConfigurationProperties("engine")
class EngineProps {
    @ConfigurationBuilder(prefixes = "")
    Builder builder = new Builder();

    // the field binds the variable of the builder
    @ConfigurationBuilder(value = "generic", prefixes = "")
    GenericBuilder<Integer> generic = new GenericBuilder<>();

    // the builder is read through the getter, which binds Integer, not through the field of the same name
    private GenericBuilder<String> accessed = new GenericBuilder<>();

    @ConfigurationBuilder(value = "accessed", prefixes = "")
    public GenericBuilder<Integer> getAccessed() { return new GenericBuilder<>(); }

    public static class GenericBuilder<T> {
        public GenericBuilder<T> limits(Map<String, T> limits) { return this; }
    }

    public static class BaseBuilder<T> {
        // inherited: the subclass binds T to Integer
        public void limitsByName(Map<String, T> limitsByName) { }
        public void limitRanges(Map<String, T[]> limitRanges) { }
    }

    public static final class Builder extends BaseBuilder<Integer> {
        // an overload of an array of the type, declared first, is not the method that sets the property
        private Builder options(Map<String, String>[] options) { return this; }
        public Builder options(Map<String, String> options) { return this; }
        public Builder arguments(List<String> arguments) { return this; }
        public Builder name(String name) { return this; }
        public Builder optionSets(Map<String, String>[] optionSets) { return this; }
        public Builder tags(String[] tags) { return this; }
        public Builder matrix(String[][] matrix) { return this; }
        public Builder ports(Map<String, List<Integer>> ports) { return this; }
        public Builder grid(Map<String, Map<String, Boolean>> grid) { return this; }
        public Builder values(List<Object> values) { return this; }
        public Builder settings(Map<String, Object> settings) { return this; }
        public Builder counts(TaggedList<String> counts) { return this; }
        public Builder limits(Swapped<Integer, String> limits) { return this; }
        public Builder anyList(List<?> anyList) { return this; }
        public Builder workingDirectory(java.nio.file.Path workingDirectory) { return this; }
        public Builder tree(Tree tree) { return this; }
        public Builder objectArrays(Map<String, Object[]> objectArrays) { return this; }
        public Builder numbers(List<Number> numbers) { return this; }
    }

    // a map of its own type
    public static class Tree extends java.util.HashMap<String, Tree> { }

    // the first type argument is a tag, not the element type
    public static class TaggedList<Tag> extends java.util.ArrayList<Integer> { }

    // the map variables are bound in the reverse order: the values are Integer
    public static class Swapped<V, K> extends java.util.HashMap<K, V> { }
}
''')

        then:
        def properties = readSchema('test.EngineProps', schema).get('properties')
        properties['options']['type'] == 'object'
        // the values of the map and the items of the list are known from the type arguments of the method
        properties['options']['additionalProperties'] == [type: 'string']
        properties['arguments']['type'] == 'array'
        properties['arguments']['items'] == [type: 'string']
        properties['name']['type'] == 'string'
        // an array is an array whatever its component, a map included
        properties['option-sets']['type'] == 'array'
        properties['option-sets']['x-micronaut-javaType'] == 'java.util.Map[]'
        properties['option-sets']['items']['type'] == 'object'
        properties['tags']['type'] == 'array'
        properties['tags']['items']['type'] == 'string'
        properties['matrix']['type'] == 'array'
        properties['matrix']['items']['type'] == 'array'
        properties['matrix']['items']['items']['type'] == 'string'
        // nested maps and collections are written to any depth
        properties['ports']['additionalProperties'] == [type: 'array', items: [type: 'integer']]
        properties['grid']['additionalProperties'] == [type: 'object', additionalProperties: [type: 'boolean']]
        // Object, or an unknown element type, accepts any value, such as [1, true]
        properties['values']['type'] == 'array'
        properties['values']['items'] == [:]
        properties['settings']['additionalProperties'] == [:]
        properties['any-list']['items'] == [:]
        // the element and value types are resolved as Iterable and Map declare them
        properties['counts']['items'] == [type: 'integer']
        properties['limits']['additionalProperties'] == [type: 'integer']
        // a Path iterates over paths but is bound from a string, not a list
        properties['working-directory']['type'] == 'string'
        // a type that contains itself is written to a bounded depth
        properties['tree']['type'] == 'object'
        properties['tree']['additionalProperties']['type'] == 'object'
        // an array of Object is still an array, of any items
        properties['object-arrays']['additionalProperties'] == [type: 'array', items: [:]]
        // a Number is any JSON number, such as [1, 2.5]
        properties['numbers']['items'] == [type: 'number']
        // a variable an inherited method takes is read as the subclass binds it
        properties['limits-by-name']['additionalProperties'] == [type: 'integer']
        // and an array of that variable keeps its dimension
        properties['limit-ranges']['additionalProperties'] == [type: 'array', items: [type: 'integer']]
        // the variable of a builder is read as the field that holds it binds it
        properties['generic'].get('properties')['limits']['additionalProperties'] == [type: 'integer']
        properties['accessed'].get('properties')['limits']['additionalProperties'] == [type: 'integer']
    }

    void "test schema properties are written in a reproducible order"() {
        given:
        String template = '''
package test;

import io.micronaut.context.annotation.*;

@EachProperty("datasources")
class Ds {
    MEMBERS
}
'''

        String url = 'private String url; public String getUrl() { return url; } public void setUrl(String url) { this.url = url; }\n'
        String poolSize = 'private int poolSize; public int getPoolSize() { return poolSize; } public void setPoolSize(int poolSize) { this.poolSize = poolSize; }\n'
        String driver = 'private String driver; public String getDriver() { return driver; } public void setDriver(String driver) { this.driver = driver; }\n'

        when:
        String schema1 = readSchemaFile(this, 'test.Ds', template.replace('MEMBERS', url + poolSize + driver))
        String schema2 = readSchemaFile(this, 'test.Ds', template.replace('MEMBERS', driver + url + poolSize))

        then: "the output is byte-for-byte identical"
        schema1 == schema2

        and: "properties are sorted by name"
        Map props = (Map) ((Map) ((Map) readSchema('test.Ds', schema1).get('$defs')).get('Entry')).get('properties')
        props.keySet() as List == ['driver', 'pool-size', 'url']
    }
}
