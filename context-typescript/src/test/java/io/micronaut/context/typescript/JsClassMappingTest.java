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
package io.micronaut.context.typescript;

import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An object handed to a Java method that declares no more than {@code Object} arrives as the Java type of its class.
 * Which class an object is of is what {@code instanceof} says, and a property named {@code constructor} says nothing.
 */
class JsClassMappingTest {

    private static final Object[] NONE = new Object[0];
    private static final String MODULE = "/app/shelf.js";
    private static final String SOURCE = """
        export class Book {
            constructor(title) {
                this.title = title;
            }
        }
        export class Novel extends Book {
        }
        export class Shelf {
            constructor(sink) {
                this.sink = sink;
            }
            book() {
                this.sink.accept(new Book('a book'));
            }
            novel() {
                this.sink.accept(new Novel('a novel'));
            }
            // a plain object that names the class as its constructor
            named() {
                this.sink.accept({ constructor: Book, title: 'not a book' });
            }
            // an object of the class that has a property of that name
            renamed() {
                const book = new Book('still a book');
                book.constructor = 'none';
                this.sink.accept(book);
            }
            // what a request may carry: each object has another value under the name
            parsed(count) {
                for (let i = 0; i < count; i++) {
                    this.sink.accept(JSON.parse('{"constructor": {"id": ' + i + '}, "title": "parsed"}'));
                }
            }
            // objects of no class that each have a prototype of their own, as those of a class made for one request
            oneOffs(count) {
                this.prototypes = [];
                for (let i = 0; i < count; i++) {
                    const prototype = { id: i };
                    this.prototypes.push(new WeakRef(prototype));
                    this.sink.accept(Object.create(prototype));
                }
            }
            alive() {
                return this.prototypes.filter((prototype) => prototype.deref() !== undefined).length;
            }
        }
        """;

    private final Sink sink = new Sink();
    private final BookMapping mapping = new BookMapping();
    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;
    private JsBean shelf;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").exceptionHandler(new JsExceptions(List.of())).build();
        netty = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem().module(MODULE, SOURCE);
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of(mapping)), null);
        shelf = new JsBean(group, MODULE, "Shelf", sink);
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void anObjectThatNamesTheClassFirstDoesNotHideTheClass() {
        shelf.callVoid("named", NONE);
        shelf.callVoid("book", NONE);
        assertFalse(sink.seen.get(0) instanceof BookData, () -> "A plain object arrived as " + sink.seen.get(0));
        assertEquals(new BookData("a book"), sink.seen.get(1));
    }

    @Test
    void anObjectThatNamesTheClassIsNotTakenForOneOfIt() {
        shelf.callVoid("book", NONE);
        shelf.callVoid("named", NONE);
        assertEquals(new BookData("a book"), sink.seen.get(0));
        assertFalse(sink.seen.get(1) instanceof BookData, () -> "A plain object arrived as " + sink.seen.get(1));
    }

    @Test
    void anObjectOfTheClassIsOneWhateverItsPropertiesAre() {
        shelf.callVoid("renamed", NONE);
        shelf.callVoid("novel", NONE);
        assertEquals(new BookData("still a book"), sink.seen.get(0));
        assertEquals(new BookData("a novel"), sink.seen.get(1));
    }

    @Test
    void objectsOfNoClassAreAskedAboutOnce() {
        shelf.callVoid("parsed", new Object[] {500});
        assertEquals(500, sink.seen.size());
        sink.seen.forEach(parsed -> assertInstanceOf(java.util.Map.class, parsed));
        // what is known of plain objects is kept once, and not once for each value they have as their constructor
        assertEquals(1, mapping.asked.get());
        shelf.callVoid("book", NONE);
        assertEquals(new BookData("a book"), sink.seen.get(500));
    }

    @Test
    void aPrototypeIsKeptNoLongerThanItsObjects() throws Exception {
        int count = 2000;
        shelf.callVoid("oneOffs", new Object[] {count});
        assertEquals(count, sink.seen.size());
        sink.seen.clear();
        int alive = count;
        for (int attempt = 0; attempt < 50 && alive > count / 10; attempt++) {
            System.gc();
            Thread.sleep(20);
            Integer counted = shelf.call("alive", Integer.class, NONE);
            alive = counted == null ? count : counted;
        }
        // the engine may hold on to the last few it has seen: what is known of the others went with them
        assertTrue(alive <= count / 10, alive + " of " + count + " prototypes are still held");
    }

    /**
     * The Java type of the class.
     *
     * @param title The title
     */
    public record BookData(String title) {
    }

    /**
     * A Java object that takes anything.
     */
    public static final class Sink {
        final List<Object> seen = new ArrayList<>();

        public void accept(Object value) {
            seen.add(value);
        }
    }

    private static final class BookMapping implements JsClassMapping<BookData> {
        final AtomicInteger asked = new AtomicInteger();

        @Override
        public Class<BookData> targetType() {
            return BookData.class;
        }

        @Override
        public BookData convert(Value value) {
            return new BookData(value.getMember("title").asString());
        }

        @Override
        public boolean isInstance(Value value) {
            asked.incrementAndGet();
            return JsConversions.isInstance(value, MODULE, "Book");
        }
    }
}
