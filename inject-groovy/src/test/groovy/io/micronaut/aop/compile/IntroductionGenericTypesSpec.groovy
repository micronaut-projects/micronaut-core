/*
 * Copyright 2017-2019 original authors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.micronaut.aop.compile

import io.micronaut.ast.transform.test.AbstractBeanDefinitionSpec
import io.micronaut.context.ApplicationContext
import io.micronaut.core.type.ReturnType
import io.micronaut.inject.BeanDefinition
import io.micronaut.inject.InstantiatableBeanDefinition
import io.micronaut.inject.writer.BeanDefinitionVisitor
/**
 * @author graemerocher
 * @since 1.0
 */
class IntroductionGenericTypesSpec extends AbstractBeanDefinitionSpec {

    void "test that generic return types are correct when implementing an interface with type arguments"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import java.net.*;

interface MyInterface<T extends URL> {

    @Executable
    T getURL();

    @Executable
    java.util.List<T> getURLs();
}


@Stub
@jakarta.inject.Singleton
interface MyBean extends MyInterface<URL> {
}

''')
        then:
        !beanDefinition.isAbstract()
        beanDefinition != null
        beanDefinition.injectedFields.size() == 0
        beanDefinition.executableMethods.size() == 2
        def getUrlMethod = beanDefinition.executableMethods.find { it.name == "getURL" }
        getUrlMethod.methodName == 'getURL'
        getUrlMethod.returnType.type == URL
        def getUrlsMethod = beanDefinition.executableMethods.find { it.name == "getURLs" }
        getUrlsMethod.returnType.type == List
        getUrlsMethod.returnType.asArgument().hasTypeVariables()
        getUrlsMethod.returnType.asArgument().typeVariables['E'].type == URL
    }


    void "test that generic return types are correct when implementing an interface with type arguments 2"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import java.net.*;

interface MyInterface<T extends Person> {
    @Executable
    reactor.core.publisher.Mono<java.util.List<T>> getPeopleSingle();

    @Executable
    T[] getPeopleArray();

    @Executable
    def <V extends java.net.URL> java.util.Map<T,V> getPeopleMap();

    @Executable
    T getPerson();

    @Executable
    java.util.List<T> getPeople();

    @Executable
    void save(T person);

    @Executable
    void saveAll(java.util.List<T> person);

    @Executable
    java.util.List<T[]> getPeopleListArray();



}


@Stub
@jakarta.inject.Singleton
interface MyBean extends MyInterface<SubPerson> {

}

class Person {}
class SubPerson extends Person {}

''')
        then:
        !beanDefinition.isAbstract()
        beanDefinition != null
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].type== List
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].typeVariables['E'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPerson").type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleArray").type.name.contains('test.SubPerson')
        returnType(beanDefinition, "getPeopleMap").typeVariables['K'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleMap").typeVariables['V'].type == URL
        returnType(beanDefinition, "getPeople").type == List
        returnType(beanDefinition, "getPeople").asArgument().hasTypeVariables()
        returnType(beanDefinition, "getPeople").asArgument().typeVariables['E'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleArray").type.isArray()
        returnType(beanDefinition, "getPeopleListArray").type == List
        returnType(beanDefinition, "getPeopleListArray").typeVariables['E'].type.isArray()

        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition)beanDefinition).instantiate(context)


        then:"the methods are invocable"
        instance.getPerson() == null
        instance.getPeople() == null
        instance.getPeopleArray() == null
        instance.getPeopleSingle() == null
        instance.save(null) == null
        instance.saveAll([]) == null

        cleanup:
        context.close()

    }


    void "test that generic return types are correct when implementing an interface without specifying the type argument"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import java.net.*;

interface MyInterface<T extends Person> {
    @Executable
    T[] getPeopleArray();

    @Executable
    def <V extends java.net.URL> java.util.Map<T,V> getPeopleMap();

    @Executable
    reactor.core.publisher.Mono<java.util.List<T>> getPeopleSingle();

    @Executable
    T getPerson();

    @Executable
    java.util.List<T> getPeople();

    @Executable
    void save(T person);

    @Executable
    void saveAll(java.util.List<T> person);

    @Executable
    java.util.List<T[]> getPeopleListArray();



}


@Stub
@jakarta.inject.Singleton
interface MyBean extends MyInterface {

}

class Person {}
class SubPerson extends Person {}

''')
        then:
        !beanDefinition.isAbstract()
        beanDefinition != null
        returnType(beanDefinition, "getPerson").type.name == 'test.Person'
        returnType(beanDefinition, "getPeopleArray").type.name.contains('test.Person')
        returnType(beanDefinition, "getPeopleMap").typeVariables['K'].type.name == 'test.Person'
        returnType(beanDefinition, "getPeopleMap").typeVariables['V'].type == URL
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].type== List
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].typeVariables['E'].type.name == 'test.Person'
        returnType(beanDefinition, "getPeople").type == List
        returnType(beanDefinition, "getPeople").asArgument().hasTypeVariables()
        returnType(beanDefinition, "getPeople").asArgument().typeVariables['E'].type.name == 'test.Person'
        returnType(beanDefinition, "getPeopleArray").type.isArray()
        returnType(beanDefinition, "getPeopleListArray").type == List
        returnType(beanDefinition, "getPeopleListArray").typeVariables['E'].type.isArray()

        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition)beanDefinition).instantiate(context)


        then:"the methods are invocable"
        instance.getPerson() == null
        instance.getPeople() == null
        instance.getPeopleArray() == null
        instance.getPeopleSingle() == null
        instance.save(null) == null
        instance.saveAll([]) == null

        cleanup:
        context.close()
    }


    void "test that generic return types are correct when implementing an interface that is pre-compiled"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import io.micronaut.aop.compile.*;
import java.net.*;


@Stub
@jakarta.inject.Singleton
@Executable
interface MyBean extends MyPrecompiledInterface {

}

class Person {}
class SubPerson extends Person {}

''')
        then:
        !beanDefinition.isAbstract()
        beanDefinition != null
        returnType(beanDefinition, "getPerson").type.name == 'io.micronaut.aop.compile.Person'
        returnType(beanDefinition, "getPeopleArray").type.name.contains('io.micronaut.aop.compile.Person')
        returnType(beanDefinition, "getPeopleMap").typeVariables['K'].type.name == 'io.micronaut.aop.compile.Person'
        returnType(beanDefinition, "getPeopleMap").typeVariables['V'].type == URL
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].type== List
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].typeVariables['E'].type.name == 'io.micronaut.aop.compile.Person'
        returnType(beanDefinition, "getPeople").type == List
        returnType(beanDefinition, "getPeople").asArgument().hasTypeVariables()
        returnType(beanDefinition, "getPeople").asArgument().typeVariables['E'].type.name == 'io.micronaut.aop.compile.Person'
        returnType(beanDefinition, "getPeopleArray").type.isArray()
        returnType(beanDefinition, "getPeopleListArray").type == List
        returnType(beanDefinition, "getPeopleListArray").typeVariables['E'].type.isArray()

        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition)beanDefinition).instantiate(context)

        then:"the methods are invocable"
        instance.getPerson() == null
        instance.getPeople() == null
        instance.getPeopleSingle() == null
        instance.save(null) == null
        instance.saveAll([]) == null
        instance.getPeopleArray() == null

        cleanup:
        context.close()
    }


    void "test that generic return types are correct when implementing an interface with type arguments precompiled"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBean' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import java.net.*;
import io.micronaut.aop.compile.*;


@Stub
@jakarta.inject.Singleton
@Executable
interface MyBean extends MyPrecompiledInterface<SubPerson> {

}

class SubPerson extends Person {}
''')
        then:
        !beanDefinition.isAbstract()
        beanDefinition != null
        returnType(beanDefinition, "getPerson").type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleArray").type.name.contains('test.SubPerson')
        returnType(beanDefinition, "getPeopleMap").typeVariables['K'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleMap").typeVariables['V'].type == URL
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].type== List
        returnType(beanDefinition, "getPeopleSingle").typeVariables['T'].typeVariables['E'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeople").type == List
        returnType(beanDefinition, "getPeople").asArgument().hasTypeVariables()
        returnType(beanDefinition, "getPeople").asArgument().typeVariables['E'].type.name == 'test.SubPerson'
        returnType(beanDefinition, "getPeopleArray").type.isArray()
        returnType(beanDefinition, "getPeopleListArray").type == List
        returnType(beanDefinition, "getPeopleListArray").typeVariables['E'].type.isArray()


        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition)beanDefinition).instantiate(context)

        then:"the methods are invocable"
        instance.getPerson() == null
        instance.getPeople() == null
        instance.getPeopleArray() == null
        instance.getPeopleSingle() == null
        instance.save(null) == null
        instance.saveAll([]) == null

        cleanup:
        context.close()
    }

    void "test that a method type variable bounded by a generic type is erased to its bound when implementing an interface that is pre-compiled"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyBus' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import io.micronaut.aop.compile.*;

@Stub
@jakarta.inject.Singleton
@Executable
interface MyBus extends JavaCommandBus {
}
''')
        then:
        !beanDefinition.isAbstract()

        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition) beanDefinition).instantiate(context)
        JavaCommand<String> command = { -> 'test' } as JavaCommand<String>

        then:"the method is invocable"
        instance.send(command) == command
        beanDefinition.getRequiredMethod("send", JavaCommand).invoke(instance, command) == command

        cleanup:
        context.close()
    }

    void "test that a class type variable bounded by a generic type is erased to its bound when implementing an interface that is pre-compiled"() {
        when:
        BeanDefinition beanDefinition = buildBeanDefinition('test.MyHandler' + BeanDefinitionVisitor.PROXY_SUFFIX, '''
package test;

import io.micronaut.aop.introduction.*;
import io.micronaut.context.annotation.*;
import io.micronaut.aop.compile.*;

@Stub
@jakarta.inject.Singleton
@Executable
interface MyHandler extends JavaCommandHandler<JavaCommand<String>> {
}
''')
        then:
        !beanDefinition.isAbstract()

        when:
        ApplicationContext context = ApplicationContext.run()
        def instance = ((InstantiatableBeanDefinition) beanDefinition).instantiate(context)
        JavaCommand<String> command = { -> 'test' } as JavaCommand<String>

        then:"the method is invocable"
        instance.handle(command) == null
        beanDefinition.getRequiredMethod("handle", JavaCommand).invoke(instance, command) == null

        cleanup:
        context.close()
    }

    ReturnType returnType(BeanDefinition bd, String name) {
        bd.findPossibleMethods(name).findFirst().get().returnType
    }
}
