package io.micronaut.inject.beans

import io.micronaut.annotation.processing.test.AbstractTypeElementSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers

class ProbeBatch2Spec extends AbstractTypeElementSpec {
    static String attempt(Closure c) {
        try { return String.valueOf(c.call()) } catch (Throwable t) { return t.class.simpleName + ': ' + (t.message ?: '').readLines().findAll{it}.take(5).join(' | ') }
    }
    static String P = '''
package test;
import io.micronaut.context.annotation.*;
import io.micronaut.core.bind.annotation.Bindable;
import io.micronaut.runtime.context.scope.Refreshable;
import jakarta.inject.*;
import java.util.*;
'''
    void "7356"() {
        given:
        def src = P + '''
@ConfigurationProperties("top") class Ctor { final List<String> t; @ConfigurationInject Ctor(@Bindable("t") List<String> targets) { t = targets; } public String toString() { return "" + t; } }
@ConfigurationProperties("top") record Rec(@Bindable("t") List<String> targets) {}
@ConfigurationProperties("top") class Prop { private List<String> targets; public List<String> getTargets() { return targets; } @Bindable("t") public void setTargets(List<String> l) { targets = l; } public String toString() { return "" + targets; } }
@ConfigurationProperties("top") interface Iface { @Bindable("t") List<String> getTargets(); }
@ConfigurationProperties("top") class PropertyAnn { final List<String> t; @ConfigurationInject PropertyAnn(@Property(name = "top.t") List<String> targets) { t = targets; } public String toString() { return "" + t; } }
@ConfigurationProperties("top") record RecPropertyAnn(@Property(name = "top.t") List<String> targets) {}
@EachProperty("many") record Each(@Parameter String name, @Property(name = "many.*.t") List<String> targets) {}
@ConfigurationProperties("top") class SetterProperty { private List<String> targets; public List<String> getTargets() { return targets; } @Property(name = "top.t") public void setTargets(List<String> l) { targets = l; } public String toString() { return "" + targets; } }
'''
        def ctx = buildContext('test.X', src, true, ['top.targets': ['by-name'], 'top.t': ['by-bindable'], 'many.a.t': ['each-t'], 'many.a.targets': ['each-name']])
        ['Ctor', 'Rec', 'Prop', 'PropertyAnn', 'RecPropertyAnn', 'SetterProperty'].each { n -> println "PROBE 7356 $n=${attempt { ctx.getBean(ctx.classLoader.loadClass('test.' + n)) }}" }
        println "PROBE 7356 Iface=${attempt { def c = ctx.classLoader.loadClass('test.Iface'); def m = c.getMethod('getTargets'); m.accessible = true; m.invoke(ctx.getBean(c)) }}"
        println "PROBE 7356 Each=${attempt { ctx.getBeansOfType(ctx.classLoader.loadClass('test.Each')) }}"
        ctx.close()
        expect: true
    }

    void "7926"() {
        given:
        def body = { String a, String b -> P + """
interface I {} class Impl2 implements I {} class Impl1 implements I {} class Base {} class Sub extends Base {}
@Factory class F { $a I one() { return new Impl1(); } $b Impl2 two() { return new Impl2(); } @Singleton Base base() { return new Base(); } @Singleton Sub sub() { return new Sub(); } }
@Singleton class NeedsI { final I i; NeedsI(I i) { this.i = i; } public String toString() { return i.getClass().getSimpleName(); } }
""" }
        [['@Singleton', '@Singleton'], ['@Bean', '@Bean']].each { p ->
            def ctx = buildContext(body(p[0], p[1]))
            def I = ctx.classLoader.loadClass('test.I')
            println "PROBE 7926 $p getBean=${attempt { ctx.getBean(I).getClass().simpleName }} inject=${attempt { ctx.getBean(ctx.classLoader.loadClass('test.NeedsI')) }} classes=${attempt { ctx.getBean(ctx.classLoader.loadClass('test.Base')).getClass().simpleName }} all=${ctx.getBeansOfType(I)*.getClass()*.simpleName}"
            ctx.close()
        }
        expect: true
    }

    void "9560"() {
        given:
        def svc = '''
interface Svc {} @Singleton @Named("first") class S1 implements Svc {} @Singleton @Named("second") class S2 implements Svc {}
'''
        def cases = [
          'private final @Named': '@Singleton class T { @Named("first") private final Svc s; T(@Named("first") Svc s) { this.s = s; } public String toString() { return "" + s.getClass().getSimpleName(); } }',
          'private final @Named no-copy': '@Singleton class T { @Named("first") private final Svc s; T(Svc s) { this.s = s; } public String toString() { return "" + s.getClass().getSimpleName(); } }',
          'package final @Named': '@Singleton class T { @Named("first") final Svc s; T(@Named("first") Svc s) { this.s = s; } public String toString() { return "" + s.getClass().getSimpleName(); } }',
          'private nonfinal @Named only': '@Singleton class T { @Named("first") private Svc s; public String toString() { return "" + s; } }',
          'package nonfinal @Named only': '@Singleton class T { @Named("first") Svc s; public String toString() { return "" + s.getClass().getSimpleName(); } }',
          'private final @Value': '@Singleton class T { @Value("${a.b}") private final String s; T(@Value("${a.b}") String s) { this.s = s; } public String toString() { return s; } }',
          'private final @Property': '@Singleton class T { @Property(name="a.b") private final String s; T(@Property(name="a.b") String s) { this.s = s; } public String toString() { return s; } }',
          'private final @Inject': '@Singleton class T { @Inject private final Svc s; T(@Named("first") Svc s) { this.s = s; } public String toString() { return "" + s.getClass().getSimpleName(); } }',
          'final initialised @Named': '@Singleton class T { @Named("first") private final Svc s = null; public String toString() { return "" + s; } }',
        ]
        cases.each { k, v ->
            println "PROBE 9560 $k=" + attempt {
                def ctx = buildContext('test.X', P + svc + v, true, ['a.b': 'val'])
                def T = ctx.classLoader.loadClass('test.T')
                def d = ctx.getBeanDefinition(T)
                "fields=${d.injectedFields*.name} -> " + attempt { ctx.getBean(T) }
            }
        }
        expect: true
    }

    void "14801"() {
        given:
        def ctx = buildContext('test.X', P + '''
@ConfigurationProperties("c") class Mut { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }
@Refreshable @ConfigurationProperties("c") class RMut { private String color; public String getColor() { return color; } public void setColor(String c) { color = c; } }
@ConfigurationProperties("c") record Rec(String color) { public String getColor() { return color; } }
@Refreshable @ConfigurationProperties("c") record RRec(String color) { public String getColor() { return color; } }
@ConfigurationProperties("c") interface If { String getColor(); }
@Refreshable @ConfigurationProperties("c") interface RIf { String getColor(); }
@EachProperty("e") record ERec(@Parameter String name, String color) { public String getColor() { return color; } }
@Refreshable @EachProperty("e") record ERRec(@Parameter String name, String color) { public String getColor() { return color; } }
@Singleton class H { final Mut m; final RMut rm; final Rec r; final RRec rr; final If i; final RIf ri; final ERec e; final ERRec er; H(Mut m, RMut rm, Rec r, RRec rr, If i, RIf ri, ERec e, ERRec er) { this.m=m; this.rm=rm; this.r=r; this.rr=rr; this.i=i; this.ri=ri; this.e=e; this.er=er; }
 public String toString() { return "Mut=" + m.getColor() + " @R Mut=" + rm.getColor() + " Rec=" + r.getColor() + " @R Rec=" + rr.getColor() + " If=" + i.getColor() + " @R If=" + ri.getColor() + " Each=" + e.getColor() + " @R Each=" + er.getColor(); } }
''', true, ['c.color': 'white', 'e.one.color': 'white'])
        def h = ctx.getBean(ctx.classLoader.loadClass('test.H'))
        println "PROBE 14801 before injected: $h"
        ctx.environment.addPropertySource(io.micronaut.context.env.PropertySource.of('n', ['c.color': 'blue', 'e.one.color': 'blue'], 10000))
        def diff = ctx.environment.refreshAndDiff()
        ctx.publishEvent(new io.micronaut.runtime.context.scope.refresh.RefreshEvent(['c.color': 'white', 'e.one.color': 'white']))
        println "PROBE 14801 diff=$diff"
        println "PROBE 14801 after injected: $h"
        println "PROBE 14801 after lookup: " + ['Mut','RMut','Rec','RRec','If','RIf','ERec','ERRec'].collect { n -> def c = ctx.classLoader.loadClass('test.'+n); def m = c.getMethod('getColor'); m.accessible = true; n + '=' + attempt { m.invoke(ctx.getBean(c)) } }
        ctx.close()
        expect: true
    }
}
