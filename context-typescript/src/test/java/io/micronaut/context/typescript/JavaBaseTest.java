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

import io.micronaut.context.polyglot.PolyglotValueConverter;
import io.micronaut.context.typescript.fixture.Plain;
import io.micronaut.context.typescript.fixture.Report;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.graalvm.polyglot.Engine;
import org.graalvm.polyglot.Value;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A class of JavaScript that extends a Java class. JavaScript cannot extend a Java class, so the module of the
 * class extends what stands in for it, as the build writes it into a module, and a Java type that extends the Java
 * class, written here as the build would write it, is tied to the JavaScript object.
 */
class JavaBaseTest {

    private static final PolyglotValueConverter<String> STRING = Value::asString;
    private static final String FIXTURES = "io.micronaut.context.typescript.fixture";

    private Engine engine;
    private EventLoopGroup netty;
    private JsEventLoopGroup group;

    @BeforeEach
    void start() {
        engine = Engine.newBuilder("js").option("engine.WarnInterpreterOnly", "false").build();
        netty = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        JsModuleFileSystem modules = new JsModuleFileSystem()
            .module("/app/sales.js", """
                import { Plain, Report } from "java:%s";
                export class Sales extends __micronautJavaBase(Report) {
                    total = 3;
                    constructor() {
                        super("ignored");
                    }
                    body() { return "total " + this.total; }
                    title() { return super.title() + ", for sales"; }
                    describe() { return "described: " + this.render(); }
                    add() { return ++this.total; }
                }
                export class Quarterly extends Sales {
                    title() { return "Quarterly. " + super.title(); }
                }
                                export class Checks {
                    kind() { return Report.kind(); }
                    plain() { return new Plain("made by new").name(); }
                    instances() {
                        return [new Sales() instanceof Report, new Plain("p") instanceof Plain, 
                            new Sales() instanceof Plain, ({}) instanceof Report, new Quarterly() instanceof Sales].join();
                    }
                    ofJava(value) { return value instanceof Report; }
                    created() {
                        const sales = new Quarterly();
                        sales.add();
                        return sales.describe();
                    }
                }
                """.formatted(FIXTURES));
        modules.javaModule(FIXTURES).type("Report").type("Plain");
        group = JsEventLoopGroup.create(engine, netty, modules, JsEventLoop.hostAccess(List.of()), null);
        group.javaBases(List.of(mapping("Sales"), mapping("Quarterly")));
    }

    // What the build would write for the run time to create the Java object of a class JavaScript creates with new
    private JsJavaBaseMapping<SalesType> mapping(String exported) {
        return new JsJavaBaseMapping<>() {
            @Override
            public Class<SalesType> targetType() {
                return SalesType.class;
            }

            @Override
            public SalesType convert(Value value) {
                return (SalesType) JsConversions.javaObject(value, SalesType.class);
            }

            @Override
            public boolean isInstance(Value value) {
                return JsConversions.isInstance(value, "/app/sales.js", exported);
            }

            @Override
            public boolean isClass(Value type) {
                return JsConversions.isClass(type, "/app/sales.js", exported);
            }

            @Override
            public SalesType adopt(Value object, Value arguments) {
                return new SalesType(object, exported);
            }
        };
    }

    @Test
    void anObjectJavaScriptCreatesWithNewIsGivenItsJavaObjectAsItCallsSuper() {
        JsBean checks = new JsBean(group, "/app/sales.js", "Checks").onOneLoop();

        // the method it inherits runs in Java, which calls what the classes of JavaScript override
        assertEquals("described: Quarterly. Report by Kim, for sales: total 4", checks.call("created", STRING));
    }

    @AfterEach
    void stop() throws Exception {
        group.close();
        netty.shutdownGracefully(0, 1, TimeUnit.SECONDS).get();
        engine.close();
    }

    @Test
    void aMethodOfTheJavaClassCallsWhatJavaScriptOverridesAndSuperReachesTheJavaMethod() {
        SalesType sales = new SalesType("Sales");

        // Java calls its own method, which calls the two the class writes, one of which calls the Java method it overrides
        assertEquals("Report by Sam, for sales: total 3", sales.render());
        // and JavaScript calls the method it inherits
        assertEquals("described: Report by Sam, for sales: total 3", sales.bean.call("describe", STRING));
    }

    @Test
    void superGoesThroughEveryClassOfJavaScriptToTheJavaClass() {
        SalesType quarterly = new SalesType("Quarterly");

        assertEquals("Quarterly. Report by Sam, for sales: total 3", quarterly.render());
    }

    @Test
    void theBeanHasOneObjectWhichEveryLoopReaches() {
        SalesType sales = new SalesType("Sales");

        // there is one Java object, so there is one JavaScript object: what one loop leaves, the next finds
        List<String> rendered = group.loops().stream().map(loop -> loop.submit(() -> {
            sales.bean.call("add", Value::asInt);
            return sales.render();
        }).join()).toList();
        assertEquals(List.of("Report by Sam, for sales: total 4", "Report by Sam, for sales: total 5"), rendered);
    }

    @Test
    void theJavaClassIsStillTheJavaClassWhereItIsNamed() {
        JsBean checks = new JsBean(group, "/app/sales.js", "Checks").onOneLoop();

        assertEquals("report", checks.call("kind", STRING));
        assertEquals("made by new", checks.call("plain", STRING));
        // an object of the class is no instance of the Java class to JavaScript, which only Java knows it to be
        assertEquals("false,true,false,false,true", checks.call("instances", STRING));
        // an object of a class written in Java is one
        Report written = new Report("Alex") {
            @Override
            protected String body() {
                return "written in Java";
            }
        };
        assertEquals(true, checks.call("ofJava", Value::asBoolean, written));
    }

    // What the build would write for a class that extends Report
    public final class SalesType extends Report implements JsBeanHolder {
        final JsBean bean;

        SalesType(String exported) {
            super("Sam");
            this.bean = new JsBean(group, "/app/sales.js", exported).extending(this, "title", "render");
        }

        SalesType(Value object, String exported) {
            super("Kim");
            this.bean = JsBean.ofObject(object, "/app/sales.js", exported, this).extending(this, "title", "render");
        }

        @Override
        public JsBean micronautJsBean() {
            return bean;
        }

        @Override
        public String title() {
            return bean.call("title", STRING);
        }

        @Override
        public String body() {
            return bean.call("body", STRING);
        }

        public String micronautSuper$title() {
            return super.title();
        }

        public String micronautSuper$render() {
            return super.render();
        }
    }
}
