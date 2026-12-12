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
import io.micronaut.context.expressions.AbstractEvaluatedExpression
import io.micronaut.context.expressions.DefaultExpressionEvaluationContext
import io.micronaut.context.exceptions.ExpressionEvaluationException
import io.micronaut.inject.visitor.TypeElementVisitor
import io.micronaut.inject.visitor.VisitorContext

/**
 * What an evaluated expression refers to where a class written in TypeScript is its context: the methods and the
 * properties of the class, those of what they return, and the contexts an annotation declares.
 */
class ExpressionContextSpec extends AbstractTypeScriptTypeElementSpec {

    private List<String> contexts = ["app.Context"]

    @Override
    protected Collection<TypeElementVisitor> getLocalTypeElementVisitors() {
        return [new TypeElementVisitor<Object, Object>() {
            @Override
            void start(VisitorContext visitorContext) {
                contexts.each { name ->
                    visitorContext.getClassElement(name).ifPresent {
                        visitorContext.expressionCompilationContextFactory.registerContextClass(it)
                    }
                }
            }
        }]
    }

    private static Object evaluate(ApplicationContext context, String prefix, Object[] arguments = null) {
        List<String> names = context.classLoader.classNames.findAll { String name -> name.startsWith(prefix) }
        assert names.size() == 1
        def expression = (AbstractEvaluatedExpression) context.classLoader.loadClass(names[0]).newInstance()
        return expression.evaluate(new DefaultExpressionEvaluationContext(null, arguments, context, null))
    }

    private static String fields(Map<String, String> expressions) {
        return '''
import { Value } from "java:io.micronaut.context.annotation";
import { Introspected } from "java:io.micronaut.core.annotation";
import { Singleton } from "java:jakarta.inject";
import type { int, JavaOptional } from "micronaut";

@Singleton
export class Expr {
''' + expressions.collect { name, expression -> "    @Value(\"$expression\")\n    $name: any;\n" }.join("\n") + "}\n"
    }

    // evaluates expressions on the fields of a class beside the context, in a context of beans that is closed again
    private Map<String, Object> evaluateAll(String context, Map<String, String> expressions) {
        ApplicationContext beans = buildContext(fields(expressions) + context)
        try {
            return expressions.keySet().collectEntries { [it, evaluate(beans, 'app.$Expr$Expr$field$' + it + '$')] }
        } finally {
            beans.close()
        }
    }

    void "the methods of a context are called, with arguments, and of what they return"() {
        when:
        def values = evaluateAll('''
@Singleton
export class Context {
    getIntValue(): int {
        return 15;
    }

    getStringValue(): string {
        return "test";
    }

    lowercase(value: string): string {
        return value.toLowerCase();
    }

    values(): string[] {
        return ["a", "b", "c"];
    }

    place(): Place {
        return new Place("here");
    }

    getType(type: any): string {
        return String(type.getName());
    }

    async later(): Promise<string> {
        return "later";
    }
}

@Introspected
export class Place {
    constructor(readonly name: string) {
    }

    describe(): string {
        return `the place ${this.name}`;
    }
}
''', [
            number : "#{ getIntValue() }",
            text   : "#{ getStringValue().toUpperCase() }",
            given  : "#{ lowercase('TEST') }",
            list   : "#{ values().get(1) }",
            data   : "#{ place().name }",
            method : "#{ place().describe() }",
            hash   : "#{ #getIntValue() + 1 }",
            type   : "#{ #getType(T(java.lang.String)) }",
            promise: "#{ later().toCompletableFuture().isCancelled() }",
            isPlace: "#{ place() instanceof T(app.Place) }",
            logic  : "#{ getIntValue() > 10 && !(getIntValue() == 3) }"
        ])

        then:
        values.number == 15 && values.number instanceof Integer
        values.text == "TEST"
        values.given == "test"
        values.list == "b"
        values.data == "here"
        values.method == "the place here"
        values.hash == 16
        values.type == "java.lang.String"
        values.promise == false
        values.isPlace == true
        values.logic == true
    }

    void "an expression has several contexts"() {
        given:
        contexts = ["app.FirstContext", "app.SecondContext", "app.ThirdContext", "app.FourthContext"]

        expect:
        evaluateAll('''
@Singleton
export class FirstContext {
    transform(value: string, repeat: int, toLower: boolean | null): string {
        return (toLower ? value.toLowerCase() : value).repeat(repeat);
    }
}

@Singleton
export class SecondContext {
    getName(): string {
        return "TEST";
    }
}

@Singleton
export class ThirdContext {
    getRepeat(): int | null {
        return 2;
    }
}

@Singleton
export class FourthContext {
    toLower(): boolean {
        return true;
    }
}
''', [value: "#{ transform(getName(), getRepeat(), toLower()) }"]) == [value: "testtest"]
    }

    void "the properties of a context are its getters and its accessors, and those of data are its fields"() {
        when:
        def values = evaluateAll('''
@Singleton
export class Context {
    getIntValue(): int {
        return 15;
    }

    isOpen(): boolean {
        return false;
    }

    get stringValue(): string {
        return "test value";
    }

    getFoo(): Foo {
        return new Foo(new Bar("test"));
    }

    getHollow(): Foo | null {
        return new Foo(null);
    }

    getNothing(): Foo | null {
        return null;
    }

    getShape(): Shape {
        return { name: "shape", inner: { size: 3 } };
    }
}

@Introspected
export class Foo {
    constructor(readonly bar: Bar | null) {
    }
}

@Introspected
export class Bar {
    constructor(readonly name: string) {
    }
}

export interface Shape {
    name: string;
    inner: Inner;
}

export interface Inner {
    size: int;
}
''', [
            number  : "#{intValue}",
            bool    : "#{ open }",
            accessor: "#{ stringValue }",
            hash    : "#{ #stringValue }",
            levels  : "#{ foo.bar.name }",
            safe    : "#{ foo?.bar?.name }",
            absent  : "#{ hollow?.bar?.name }",
            nothing : "#{ nothing?.bar?.name }",
            shape   : "#{ shape.name + shape.inner.size }"
        ])

        then:
        values == [number: 15, bool: false, accessor: "test value", hash: "test value", levels: "test", safe: "test", absent: null, nothing: null, shape: "shape3"]
    }

    void "safe navigation goes through an Optional"() {
        expect:
        evaluateAll('''
import { Optional } from "java:java.util";

@Singleton
export class Context {
    getFoo(): JavaOptional<Foo> {
        return Optional.of(new Foo());
    }
}

@Singleton
export class Foo {
    getBar(): JavaOptional<Bar> {
        return Optional.empty();
    }

    getOther(): JavaOptional<Bar> {
        return Optional.of(new Bar());
    }
}

@Singleton
export class Bar {
    getName(): string {
        return "test";
    }
}
''', [absent: "#{ foo?.bar?.name }", present: "#{ foo?.other?.name }", method: "#{ foo?.other?.getName() }"]) == [absent: null, present: "test", method: "test"]
    }

    void "a property of nothing fails the evaluation"() {
        when:
        evaluateAll('''
@Singleton
export class Context {
    getFoo(): Foo {
        return new Foo(null);
    }
}

@Introspected
export class Foo {
    constructor(readonly bar: Bar | null) {
    }
}

@Introspected
export class Bar {
    constructor(readonly name: string) {
    }
}
''', [value: "#{ foo.bar.name }"])

        then:
        def e = thrown(ExpressionEvaluationException)
        e.message.startsWith("Can not evaluate expression [null]")
    }

    void "an array and a map of TypeScript are a list and a map"() {
        expect:
        evaluateAll('''
@Singleton
export class Context {
    get list(): int[] {
        return [1, 2, 3];
    }

    index(): int {
        return 1;
    }

    foos(): (Foo | null)[] {
        return [new Foo("one"), new Foo("two"), null];
    }

    getMap(): Map<string, string> {
        return new Map([["foo", "bar"], ["baz", "stuff"]]);
    }

    getRecord(): Record<string, string> {
        return { foo: "recorded" };
    }

    get none(): string[] {
        return [];
    }
}

@Introspected
export class Foo {
    constructor(readonly name: string) {
    }
}
''', [
            one   : "#{list[1]}",
            two   : "#{list[index()]}",
            three : "#{not empty list}",
            four  : "#{foos()[1].name}",
            five  : "#{foos()[2]?.name}",
            six   : "#{map['foo']}",
            seven : "#{not empty map}",
            eight : "#{record['foo']}",
            nine  : "#{empty none}"
        ]) == [one: 2, two: 2, three: true, four: "two", five: null, six: "bar", seven: true, eight: "recorded", nine: true]
    }

    void "an array is handed over as a list, also the one a rest parameter takes"() {
        expect:
        evaluateAll('''
@Singleton
export class Context {
    multiplyLength(values: string[], times: int): int {
        return values.length * times;
    }

    values(): string[] {
        return ["a", "b", "c"];
    }

    countLength(values: string[]): int {
        return values.length;
    }

    countRest(...values: string[]): int {
        return values.length;
    }

    nested(): string[][] {
        return [["a", "b", "c"], ["a", "b"]];
    }

    countNested(values: string[][]): int {
        return values.reduce((sum, inner) => sum + inner.length, 0);
    }
}
''', [
            a: "#{ #countLength(#values()) }",
            b: "#{ #multiplyLength(#values(), 3) }",
            c: "#{ #countNested(#nested()) }",
            d: "#{ #countRest(#values()) }"
        ]) == [a: 3, b: 9, c: 5, d: 3]
    }

    void "an argument is matched to what a method takes as Java matches it"() {
        expect: "an int is widened to the double of a number, and null is given where the type may be null"
        evaluateAll('''
@Singleton
export class Context {
    half(value: number): number {
        return value / 2;
    }

    text(value: string | null): string {
        return value ?? "nothing";
    }
}
''', [half: "#{ half(5) }", text: "#{ text(null) }"]) == [half: 2.5d, text: "nothing"]

        when: "a long is no int"
        evaluateAll('''
@Singleton
export class Context {
    narrowing(value: int): int {
        return value;
    }
}
''', [value: "#{ narrowing(1L) }"])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("No method [ narrowing(")
    }

    void "a method that two contexts have is refused"() {
        given:
        contexts = ["app.FirstContext", "app.SecondContext"]

        when:
        evaluateAll('''
@Singleton
export class FirstContext {
    text(value: string): string {
        return "first";
    }
}

@Singleton
export class SecondContext {
    text(value: string): string {
        return "second";
    }
}
''', [value: "#{ text('x') }"])

        then:
        def e = thrown(RuntimeException)
        e.message.contains("Ambiguous expression evaluation context reference. Found 2 matching methods")
    }

    void "static methods of a TypeScript class and of a Java class are called by the type"() {
        expect:
        evaluateAll('''
export class Tools {
    static join(first: string, second: string): string {
        return first + "-" + second;
    }
}
''', [
            own  : "#{ T(app.Tools).join('a', 'b') }",
            java : "#{ T(java.lang.Math).max(1, 2) }",
            value: "#{ T(Integer).valueOf('10') }",
            text : "#{ T(String).join(',', 'a', 'b').repeat(2) }"
        ]) == [own: "a-b", java: 2, value: 10, text: "a,ba,b"]
    }

    void "the constant of an enum is handed over"() {
        expect:
        evaluateAll('''
@Singleton
export class Context {
    size(): Size {
        return Size.Large;
    }

    isLarge(size: Size): boolean {
        return size === Size.Large;
    }
}

export enum Size {
    Small = "small",
    Large = "large"
}
''', [
            handed : "#{ isLarge(size()) }",
            same   : "#{ size() == size() }"
        ]) == [handed: true, same: true]
    }

    void "an annotation and a member of it declare a context, with or without the parameters of the method"() {
        given:
        ApplicationContext context = buildContext('''
import { AnnotationExpressionContext, Executable } from "java:io.micronaut.context.annotation";
import { Singleton } from "java:jakarta.inject";
import { annotation } from "micronaut";

@Singleton
export class CustomContext {
    getAnnotationLevelValue(): string {
        return "annotationLevelValue";
    }

    getValue(): string {
        return "contextValue";
    }
}

@AnnotationExpressionContext(CustomContext)
class OnTypeMembers {
    declare value: string;
}
export const OnType = annotation(OnTypeMembers);

class OnMemberMembers {
    @AnnotationExpressionContext(CustomContext)
    declare customValue: string;
}
export const OnMember = annotation(OnMemberMembers);

@AnnotationExpressionContext({ value: CustomContext, methodArguments: false })
class ExcludedMembers {
    declare value: string;
}
export const Excluded = annotation(ExcludedMembers);

class ExcludedOnMemberMembers {
    @AnnotationExpressionContext({ value: CustomContext, methodArguments: false })
    declare customValue: string;
}
export const ExcludedOnMember = annotation(ExcludedOnMemberMembers);

@Singleton
@OnType("#{ #getAnnotationLevelValue() }")
export class First {
}

@Singleton
@OnMember({ customValue: "#{ #getAnnotationLevelValue() }" })
export class Second {
}

@Singleton
export class Third {
    @Executable
    @Excluded("#{ value }")
    onType(value: string): void {
    }

    @Executable
    @ExcludedOnMember({ customValue: "#{ value }" })
    onMember(value: string): void {
    }

    @Executable
    @OnType("#{ #getValue() + argument }")
    included(argument: string): void {
    }

    @Executable
    @Excluded("#{ value }")
    static onStatic(value: string): void {
    }
}
''')

        expect:
        evaluate(context, 'app.$First$Expr$') == "annotationLevelValue"
        evaluate(context, 'app.$Second$Expr$') == "annotationLevelValue"
        evaluate(context, 'app.$Third$Expr$method$onType$') == "contextValue"
        evaluate(context, 'app.$Third$Expr$method$onMember$') == "contextValue"
        evaluate(context, 'app.$Third$Expr$method$included$', "Argument") == "contextValueArgument"
        evaluate(context, 'app.$Third$Expr$method$onStatic$') == "contextValue"

        cleanup:
        context?.close()
    }
}
