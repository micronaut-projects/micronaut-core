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
package io.micronaut.test.introspection.provided;

import io.micronaut.core.beans.BeanIntrospection;
import org.junit.jupiter.api.Test;

import static io.micronaut.core.beans.BeanIntrospection.FORCE_NULL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A type created by a builder of its own keeps the builder's default for an argument left unset once the
 * caller sets an argument to {@link BeanIntrospection#FORCE_NULL}.
 */
class ProvidedArgumentsBuilderTest {

    private final BeanIntrospection<Contact> introspection = BeanIntrospection.getIntrospection(Contact.class);

    @Test
    void anUnsetNullableArgumentIsPassedAsNullWithoutPresence() {
        // the behaviour without FORCE_NULL is unchanged: a nullable argument left unset is passed as null
        Contact contact = introspection.builder().with("name", "Fred").build();

        assertEquals("Fred", contact.getName());
        assertNull(contact.getNickname());
    }

    @Test
    void forceNullKeepsTheBuilderDefaultOfAnUnsetArgument() {
        Contact unset = introspection.builder().with("name", FORCE_NULL).build();
        Contact explicit = introspection.builder().with("name", "Fred").with("nickname", FORCE_NULL).build();

        assertNull(unset.getName());
        assertEquals("nick", unset.getNickname());
        assertEquals("Fred", explicit.getName());
        assertNull(explicit.getNickname());
    }

    @Test
    void instantiateWithForceNull() {
        Contact explicit = introspection.instantiate(true, new Object[] {"Fred", FORCE_NULL});
        Contact nameOmitted = introspection.instantiate(false, new Object[] {null, "Freddy"});

        assertEquals("Fred", explicit.getName());
        assertNull(explicit.getNickname());
        // without FORCE_NULL only a nullable argument left unset is passed as null, as before: name is not nullable
        assertEquals("anonymous", nameOmitted.getName());
        assertEquals("Freddy", nameOmitted.getNickname());
        assertNull(introspection.instantiate(true, new Object[] {"Fred", null}).getNickname());

        Contact omittedNickname = introspection.instantiate(false, new Object[] {FORCE_NULL, null});
        assertNull(omittedNickname.getName());
        assertEquals("nick", omittedNickname.getNickname());
    }

    @Test
    void aFlagMethodIsCalledOnlyForAnExplicitTrue() {
        BeanIntrospection<Tracer> tracers = BeanIntrospection.getIntrospection(Tracer.class);

        assertFalse(tracers.builder().with("name", "t").build().isTracing());
        assertFalse(tracers.builder().with("enableTracing", FORCE_NULL).build().isTracing());
        assertFalse(tracers.builder().with("enableTracing", false).with("name", FORCE_NULL).build().isTracing());
        assertTrue(tracers.builder().with("enableTracing", true).build().isTracing());
    }

    @Test
    void aNullCopiedFromAnExistingBeanStaysNullOncePresenceIsTracked() {
        BeanIntrospection<Card> cards = BeanIntrospection.getIntrospection(Card.class);
        Card existing = new Card("Fred", null);

        Card copied = cards.builder().with(existing).build();
        Card tracked = cards.builder().with(existing).with("name", FORCE_NULL).build();

        assertEquals("Fred", copied.getName());
        assertNull(copied.getNickname());
        assertNull(tracked.getName());
        assertNull(tracked.getNickname());
    }

    @Test
    void aValueSetBeforeCopyingAnExistingBeanIsKeptForACopiedNull() {
        BeanIntrospection<Card> cards = BeanIntrospection.getIntrospection(Card.class);
        Card existing = new Card("Fred", null);

        Card kept = cards.builder().with("nickname", "chosen").with(existing).build();
        Card keptTracked = cards.builder().with("nickname", "chosen").with(existing).with("name", FORCE_NULL).build();

        assertEquals("Fred", kept.getName());
        assertEquals("chosen", kept.getNickname());
        assertNull(keptTracked.getName());
        assertEquals("chosen", keptTracked.getNickname());
    }
}
