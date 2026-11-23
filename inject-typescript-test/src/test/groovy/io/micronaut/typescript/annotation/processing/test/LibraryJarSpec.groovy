/*
 * Copyright 2017-2026 original authors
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
package io.micronaut.typescript.annotation.processing.test

import io.micronaut.context.ApplicationContext
import io.micronaut.typescript.compiler.TypeScriptCompiler
import io.micronaut.typescript.tool.TypeScriptCompile
import spock.lang.Requires
import spock.lang.Specification
import spock.lang.TempDir

import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * A library written in TypeScript, as a build makes one: its sources are compiled into a directory of classes, that
 * directory is packed as a jar, and an application is compiled against the jar and run with it. The build tool is
 * the one a task of Gradle or Maven starts.
 */
@Requires({ System.getProperty("micronaut.typescript.tsc") })
class LibraryJarSpec extends Specification {

    private static final String SHOP = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import { Qualifier, Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

export const Featured = annotation(Qualifier);

export type Id = string;

@Serdeable
export class Item {
    constructor(readonly name: string, readonly price: number) {
    }

    doubled() {
        return new Item(this.name, this.price * 2);
    }
}

export enum Wrapping {
    Plain = "plain",
    Gift = "gift",
}

export interface Basket {
    owner: string;
    items: Item[];
}

export class OutOfStock extends Error {
}

@Singleton
export class Stock {
    private readonly items = [new Item("shirt", 20), new Item("hat", 5)];

    find(name: string) {
        const item = this.items.find(candidate => candidate.name === name);
        if (!item) {
            throw new OutOfStock(name);
        }
        return item;
    }
}
'''

    // a source that declares no alias: an application reads nothing of it but the model the library kept
    private static final String PRICES = '''\
import { Serdeable } from "java:io.micronaut.serde.annotation";
import type { int } from "micronaut";

@Serdeable
export class Price {
    constructor(readonly amount: number, readonly units: int) {
    }
}
'''

    private static final String ORDERS = '''\
import { Singleton } from "java:jakarta.inject";
import { Basket, Featured, Id, Item, OutOfStock, Stock, Wrapping } from "../shop/items";
import { Price } from "../shop/prices";

export class Offer extends Item {
    constructor(name: string, price: number, readonly discount: number) {
        super(name, price);
    }
}

@Singleton
@Featured
export class Orders {
    constructor(private readonly stock: Stock) {
    }

    id(name: string): Id {
        return "id-" + name;
    }

    basket(owner: string, name: string): Basket {
        return { owner, items: [this.stock.find(name).doubled()] };
    }

    offer(name: string): Item {
        const item = this.stock.find(name);
        return new Offer(item.name, item.price, 2);
    }

    price(name: string): Price {
        return new Price(this.stock.find(name).price, 3);
    }

    units(price: Price) {
        return price.units;
    }

    wrapped(wrapping: Wrapping): Wrapping {
        return wrapping === Wrapping.Gift ? Wrapping.Plain : Wrapping.Gift;
    }

    missing(name: string): string {
        try {
            this.stock.find(name);
            return "found";
        } catch (e) {
            return e instanceof OutOfStock ? "out of stock: " + e.message : "failed";
        }
    }
}
'''

    @TempDir
    Path directory

    // what the last compilation told the build
    private String messages = ""

    void "an application is compiled against the jar of a library and runs with it"() {
        given:
        Path library = compile("library", ["shop/items.ts": SHOP, "shop/prices.ts": PRICES], [])
        Path jar = jar(library, "shop-1.0.jar")
        library.toFile().deleteDir()

        when: "the application is compiled with nothing of the library but its jar"
        Path application = compile("application", ["orders/orders.ts": ORDERS], [jar])

        then: "it has the classes of its own sources, and of the library only the shape it is the first to name"
        Files.exists(application.resolve("orders/Orders.class"))
        Files.exists(application.resolve("orders/Offer.class"))
        application.resolve("shop").toFile().list().findAll { !it.contains('$') }.sort() == ["Basket.class", "BasketTargetTypeMapping.class"]
        Files.exists(application.resolve(TypeScriptCompile.DECLARATIONS + "orders/orders.d.ts"))
        !Files.exists(application.resolve(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"))

        and: "the jar has the declarations of the library, with the type its compiler worked out, and not its sources"
        String declarations = new String(bytes(jar, TypeScriptCompile.DECLARATIONS + "shop/items.d.ts"))
        declarations.contains("find(name: string): Item;")
        declarations.contains("private readonly items;")
        !declarations.contains("shirt")
        !entries(jar).any { it.endsWith(".ts") && !it.endsWith(".d.ts") }
        entries(jar).contains(TypeScriptCompile.MODEL)

        when: "the application runs with its classes and the jar"
        ClassLoader loader = new URLClassLoader([application.toUri().toURL(), jar.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).properties(["micronaut.typescript.event-loops": 2]).start()
        def orders = context.getBean(loader.loadClass("orders.Orders"))
        def basket = orders.basket("Ada", "shirt")
        def offer = orders.offer("hat")

        then: "a shape of the library, written by the application that names it first, holds data of the library"
        basket.owner == "Ada"
        basket.items*.name == ["shirt"]
        basket.items*.price == [40d]
        basket.items[0].getClass() == loader.loadClass("shop.Item")

        and: "a class of the application that extends one of the library arrives as itself"
        offer.getClass() == loader.loadClass("orders.Offer")
        offer.discount == 2d

        and: "an annotation and an alias of the library are known for what they are, which its declarations do not say"
        context.getBeanDefinition(loader.loadClass("orders.Orders")).hasAnnotation("shop.Featured")
        orders.id("hat") == "id-hat"

        and: "data of a source the application read only the model of is data, and its int is one where it is handed on"
        def price = orders.price("hat")
        price.getClass() == loader.loadClass("shop.Price")
        price.units == 3
        loader.loadClass("orders.Orders").getMethod("units", loader.loadClass("shop.Price")).returnType == int
        orders.units(price) == 3

        and: "an enum and an error of the library are what they were there"
        orders.wrapped(loader.loadClass("shop.Wrapping").enumConstants.find { it.name() == "GIFT" }).name() == "PLAIN"
        orders.missing("coat") == "out of stock: coat"

        cleanup:
        context?.close()
        loader?.close()
    }

    void "an application imports from a library by the name of a package (BL95)"() {
        given:
        Path library = compile("library", ["shop/items.ts": SHOP, "shop/prices.ts": PRICES, "index.ts": 'export { Price } from "./shop/prices";\n'], [],
            TypeScriptCompile.DEFAULT_PACKAGES, "@example/shop")
        Path jar = jar(library, "shop-1.0.jar")
        library.toFile().deleteDir()

        expect: "the jar says the name, and the run time the module behind each import"
        new String(bytes(jar, "META-INF/micronaut/typescript/library.name")) == "@example/shop"
        new String(bytes(jar, "META-INF/micronaut/typescript/package.imports")).readLines() as Set == [
            "@example/shop/shop/items /shop/items.js", "@example/shop/shop/prices /shop/prices.js", "@example/shop/index /index.js", "@example/shop /index.js"] as Set

        when: "the application imports by the name, and one of its sources by the path as before"
        String orders = ORDERS.replace('"../shop/items"', '"@example/shop/shop/items"').replace('"../shop/prices"', '"@example/shop"')
        Path application = compile("application", ["orders/orders.ts": orders], [jar])
        ClassLoader loader = new URLClassLoader([application.toUri().toURL(), jar.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        def ordering = context.getBean(loader.loadClass("orders.Orders"))

        then: "they are the same types and the same objects as by the path"
        ordering.price("hat").units == 3
        ordering.offer("hat").name == "hat"
        ordering.missing("coat") == "out of stock: coat"

        and: "an editor is told of the names"
        Files.readString(directory.resolve("application/work/tsconfig.editor.json")).contains('"@example/shop": ["./.micronaut/library/index"]')

        when: "a name that is none"
        new TypeScriptCompile(Path.of("tsc"), [], [], directory, directory, [], []).name("../shop")

        then:
        thrown(IllegalArgumentException)

        cleanup:
        context?.close()
    }

    void "two libraries that each write the Java type of a shape of a third are used together"() {
        given: "a library whose shape no signature of its own names"
        Path shapes = jar(compile("shapes", ["geometry/shapes.ts": '''\
export interface Point {
    x: number;
    y: number;
}
'''], []), "shapes.jar")

        and: "two libraries that name it, neither of which knows the other"
        Path lines = jar(compile("lines", ["lines/lines.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Point } from "../geometry/shapes";

@Singleton
export class Lines {
    start(): Point {
        return { x: 1, y: 2 };
    }
}
'''], [shapes]), "lines.jar")
        Path circles = jar(compile("circles", ["circles/circles.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Point } from "../geometry/shapes";

@Singleton
export class Circles {
    radius(centre: Point, edge: Point): number {
        return Math.abs(edge.x - centre.x);
    }
}
'''], [shapes]), "circles.jar")

        when: "an application uses both"
        Path application = compile("application", ["app/drawing.ts": '''\
import { Singleton } from "java:jakarta.inject";
import { Point } from "../geometry/shapes";
import { Circles } from "../circles/circles";
import { Lines } from "../lines/lines";

@Singleton
export class Drawing {
    constructor(private readonly lines: Lines, private readonly circles: Circles) {
    }

    origin(): Point {
        return this.lines.start();
    }

    radius(): number {
        return this.circles.radius(this.lines.start(), { x: 5, y: 2 });
    }
}
'''], [shapes, lines, circles])
        ClassLoader loader = new URLClassLoader([application, shapes, lines, circles].collect { it.toUri().toURL() } as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).properties(["micronaut.typescript.event-loops": 2]).start()
        def drawing = context.getBean(loader.loadClass("app.Drawing"))

        then: "each of the two wrote the Java type, alike, so the build has nothing to say, and the application did not"
        !messages.contains("warning:")
        entries(lines).contains("geometry/Point.class")
        entries(circles).contains("geometry/Point.class")
        !entries(shapes).contains("geometry/Point.class")
        !Files.exists(application.resolve("geometry"))
        bytes(lines, "geometry/Point.class") == bytes(circles, "geometry/Point.class")

        and: "the application runs with the one that is first on its class path, and with one bean that converts it"
        drawing.origin().x == 1d
        drawing.radius() == 4d
        drawing.origin().getClass() == loader.loadClass("geometry.Point")
        loader.loadClass("geometry.Point").protectionDomain.codeSource.location.path.endsWith("lines.jar")
        context.getBeansOfType(loader.loadClass("geometry.PointTargetTypeMapping")).size() == 1

        cleanup:
        context?.close()
        loader?.close()
    }

    // Compiles sources as a task of a build does, against the class path of the tests and what is named
    @Requires({ System.getProperty("micronaut.typescript.maven") })
    void "a jar that Maven packs is a library as one of Gradle is"() {
        given: "the classes of a library where Maven keeps them"
        Path project = directory.resolve("maven")
        Files.createDirectories(project.resolve("target"))
        Files.move(compile("library", ["shop/items.ts": SHOP, "shop/prices.ts": PRICES], []), project.resolve("target/classes"))
        Files.writeString(project.resolve("pom.xml"), '''\
<project xmlns="http://maven.apache.org/POM/4.0.0">
  <modelVersion>4.0.0</modelVersion>
  <groupId>example</groupId>
  <artifactId>shop</artifactId>
  <version>1.0</version>
  <packaging>jar</packaging>
  <properties>
    <maven.test.skip>true</maven.test.skip>
    <project.build.sourceEncoding>UTF-8</project.build.sourceEncoding>
  </properties>
</project>
''')

        when: "Maven packs them, with the plugins it has"
        Process maven = new ProcessBuilder(System.getProperty("micronaut.typescript.maven"), "-o", "-q", "package")
            .directory(project.toFile()).redirectErrorStream(true).start()
        String told = maven.inputStream.text
        Path jar = project.resolve("target/shop-1.0.jar")

        then:
        maven.waitFor() == 0
        Files.exists(jar)
        entries(jar).contains("META-INF/maven/example/shop/pom.xml")
        entries(jar).contains(TypeScriptCompile.MODEL)
        entries(jar).contains(TypeScriptCompile.DECLARATIONS + "shop/items.d.ts")

        when: "an application is compiled against the jar and runs with it"
        Path application = compile("application", ["orders/orders.ts": ORDERS], [jar])
        ClassLoader loader = new URLClassLoader([application.toUri().toURL(), jar.toUri().toURL()] as URL[], getClass().classLoader)
        ApplicationContext context = ApplicationContext.builder().classLoader(loader).start()
        def orders = context.getBean(loader.loadClass("orders.Orders"))

        then: "the beans, the data, the shapes and the errors of the library are found in it"
        messages == ""
        orders.offer("hat").discount == 2d
        orders.basket("Ada", "shirt").items*.name == ["shirt"]
        orders.price("hat").units == 3
        orders.missing("coat") == "out of stock: coat"

        cleanup:
        context?.close()
        loader?.close()
        told
    }

    void "an editor is given a configuration that checks the sources as the build does, against the Java API and the library (BL38)"() {
        given:
        Path library = compile("library", ["shop/items.ts": SHOP, "shop/prices.ts": PRICES], [])
        Path jar = jar(library, "shop-1.0.jar")
        compile("application", ["orders/orders.ts": ORDERS], [jar])
        Path source = directory.resolve("application/src")
        Path work = directory.resolve("application/work")

        expect: "the work directory has the configuration, and the declarations of the library beside those of the Java API"
        Files.exists(work.resolve(TypeScriptCompiler.EDITOR_CONFIGURATION))
        Files.readString(work.resolve(TypeScriptCompiler.LIBRARY_DIRECTORY + "/shop/items.d.ts")).contains("find(name: string): Item;")

        when: "a tsconfig.json of the source directory extends it, as the guide says, and the compiler checks the project as an editor does"
        Files.writeString(source.resolve("tsconfig.json"), '{ "extends": "../work/' + TypeScriptCompiler.EDITOR_CONFIGURATION + '" }')
        String checked = check(source)

        then: "the sources check, the imports of java: modules and of the library resolved"
        checked == ""

        when: "the declarations are checked too, which the configuration skips as the build does"
        checked = check(source, "--skipLibCheck", "false")

        then: "the declarations of the Java API and of the library check on their own (BL133)"
        checked == ""

        when: "a source has an error"
        Path orders = source.resolve("orders/orders.ts")
        Files.writeString(orders, Files.readString(orders) + "\nexport const wrong: number = new Item(\"hat\", 1).name;\n")
        checked = check(source)

        then: "it is reported in the file of the source directory"
        checked.contains("orders/orders.ts(")
        checked.contains("TS2322")
    }

    void "a package that a source imports is declared without being named (BL28)"() {
        when: "only the packages of Micronaut are named, and a source imports from SLF4J and the JDK"
        compile("logging", ["app/names.ts": '''\
import { LoggerFactory } from "java:org.slf4j";
import type { Duration } from "java:java.time";

export function loggerName(name: string): string {
    return LoggerFactory.getLogger(name).getName();
}

export function seconds(duration: Duration): number {
    return duration.toSeconds();
}
'''], [], ["io.micronaut."])
        Path types = directory.resolve("logging/work/.micronaut/types/java")

        then: "the packages imported are declared and the calls check"
        Files.readString(types.resolve("org.slf4j.d.ts")).contains("getLogger(arg0: string): Logger;")
        Files.readString(types.resolve("java.time.d.ts")).contains("class Duration")

        and: "of a package that no source imports, the types the declared API names are, and no others"
        Files.readString(types.resolve("org.slf4j.event.d.ts")).contains("class Level")
        !Files.readString(types.resolve("org.slf4j.event.d.ts")).contains("class SubstituteLoggingEvent")
        !Files.exists(types.resolve("org.slf4j.helpers.d.ts"))
        !Files.exists(types.resolve("jakarta.annotation.sql.d.ts"))
    }

    void "Object of Java is imported beside a class that implements a Java interface (BL114)"() {
        when:
        compile("objects", ["app/names.ts": '''\
import { Object as JavaObject, Comparable, Runnable } from "java:java.lang";
import { Comparator } from "java:java.util";
import type { int } from "micronaut";
import { MethodInterceptor, MethodInvocationContext } from "java:io.micronaut.aop";
import { BeanCreatedEvent, BeanCreatedEventListener } from "java:io.micronaut.context.event";
import { Supplier } from "java:java.util.function";
import { Ordered } from "java:io.micronaut.core.order";
import { Singleton } from "java:jakarta.inject";

@Singleton
export class First implements Ordered {
    getOrder(): number {
        return 1;
    }

    made(): JavaObject {
        return new JavaObject();
    }
}

@Singleton
export class Longest implements Comparator.Required<string> {
    compare(one: string, other: string): int {
        return one.length - other.length;
    }
}

@Singleton
export class Made implements BeanCreatedEventListener<First> {
    onCreated(event: BeanCreatedEvent<First>): First {
        return event.getBean();
    }
}

@Singleton
export class Around implements MethodInterceptor.Required<JavaObject, JavaObject> {
    intercept(context: MethodInvocationContext<JavaObject, JavaObject>): any {
        return context.proceed();
    }
}

@Singleton
export class Run implements Runnable {
    run(): void {
    }
}

@Singleton
export class Named implements Supplier<string> {
    get(): string {
        return "named";
    }
}
'''], [])

        then:
        noExceptionThrown()
    }

    void "the values a property of the configuration may have are in its schema (BL130)"() {
        when:
        Path output = compile("configured", ["app/engine.ts": '''\
import { ConfigurationProperties } from "java:io.micronaut.context.annotation";
import { AllowedValues } from "java:io.micronaut.core.annotation";
import type { int } from "micronaut";

/** The engine of the application. */
@ConfigurationProperties("engine")
export class EngineConfiguration {
    /** How it is fuelled. */
    @AllowedValues(["petrol", "electric"])
    fuel = "petrol";

    /** How many cylinders it has. */
    cylinders: int = 4;
}
'''], [])
        String schemas = Files.walk(output).withCloseable { files ->
            files.filter { it.toString().endsWith(".json") && it.toString().contains("META-INF") }.collect { it.fileName.toString() + "\n" + Files.readString(it) }.join("\n")
        }

        then:
        schemas.contains('"petrol"')
        schemas.contains('"electric"')
        schemas.contains("How many cylinders it has.")
    }

    // Runs the compiler on the project of a tsconfig.json, writing nothing, and returns what it reports
    private static String check(Path project, String... options) {
        Process process = new ProcessBuilder([System.getProperty("micronaut.typescript.tsc"), "-p", project.resolve("tsconfig.json").toString(), "--pretty", "false"] + options.toList())
            .redirectErrorStream(true).start()
        String output = process.inputStream.text
        process.waitFor()
        return output.trim()
    }

    private Path compile(String name, Map<String, String> sources, List<Path> against) {
        return compile(name, sources, against, TypeScriptCompile.DEFAULT_PACKAGES)
    }

    private Path compile(String name, Map<String, String> sources, List<Path> against, List<String> packages, String library = null) {
        Path source = directory.resolve(name + "/src")
        sources.each { String path, String text ->
            Path file = source.resolve(path)
            Files.createDirectories(file.parent)
            Files.writeString(file, text)
        }
        Path output = directory.resolve(name + "/classes")
        List<Path> classpath = against + System.getProperty("java.class.path").split(File.pathSeparator).collect { Path.of(it) }
        ByteArrayOutputStream told = new ByteArrayOutputStream()
        TypeScriptCompile compile = new TypeScriptCompile(Path.of(System.getProperty("micronaut.typescript.tsc")), [source], classpath, output,
            directory.resolve(name + "/work"), packages, [])
        if (library != null) {
            compile.name(library)
        }
        boolean compiled = compile.run(new PrintStream(told, true))
        messages = told.toString()
        assert compiled: messages
        return output
    }

    private static Path jar(Path classes, String name) {
        Path jar = classes.parent.resolve(name)
        new JarOutputStream(Files.newOutputStream(jar)).withCloseable { JarOutputStream out ->
            Files.walk(classes).withCloseable { files ->
                // with its directories, as a build writes a jar: the services of a jar are found by their directory
                files.filter { it != classes }.sorted().forEach { Path file ->
                    String entry = classes.relativize(file).toString().replace(File.separatorChar, (char) '/')
                    out.putNextEntry(new JarEntry(Files.isDirectory(file) ? entry + "/" : entry))
                    if (Files.isRegularFile(file)) {
                        out.write(Files.readAllBytes(file))
                    }
                    out.closeEntry()
                }
            }
        }
        return jar
    }

    private static List<String> entries(Path jar) {
        new java.util.jar.JarFile(jar.toFile()).withCloseable { it.entries().collect { it.name } }
    }

    private static byte[] bytes(Path jar, String entry) {
        new java.util.jar.JarFile(jar.toFile()).withCloseable { it.getInputStream(it.getEntry(entry)).bytes }
    }
}
