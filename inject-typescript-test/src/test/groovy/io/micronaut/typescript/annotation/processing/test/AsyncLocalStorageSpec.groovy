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

import java.util.concurrent.TimeUnit

/**
 * The module {@code node:async_hooks} of the run time: a store that a call is run with is found by every function
 * of the call, across what they await.
 */
class AsyncLocalStorageSpec extends AbstractTypeScriptTypeElementSpec {

    void "a store is there for the call it is run with, across what the call awaits"() {
        given:
        ApplicationContext context = buildContext('''\
import { AsyncLocalStorage, AsyncResource } from "node:async_hooks";
import hooks from "async_hooks";
import { Singleton } from "java:jakarta.inject";

type Request = { id: string };
const requests = new AsyncLocalStorage<Request>({ name: "requests" });
const counted = new AsyncLocalStorage<number>({ defaultValue: 0 });

function id(): string {
    return requests.getStore()?.id ?? "none";
}

@Singleton
export class Stores {
    plain(): string {
        const inside = requests.run({ id: "a" }, () => id() + requests.run({ id: "b" }, id) + id());
        const left = requests.run({ id: "a" }, () => requests.exit(id));
        const nothing = requests.run(null as unknown as Request, () => String(requests.getStore()));
        const added = requests.run({ id: "a" }, (one: number, two: number) => one + two, 1, 2);
        return [id(), inside, left, nothing, added, requests.name, counted.getStore(), counted.run(3, () => counted.getStore()),
            hooks.AsyncLocalStorage === AsyncLocalStorage].join(",");
    }

    // two calls wait for one promise, which a third settles, and then for a timer of their own
    async shared(): Promise<string> {
        let open!: () => void;
        const gate = new Promise<void>((resolve) => { open = resolve; });
        const wait = async (): Promise<string> => {
            const before = id();
            await gate;
            const between = id();
            await new Promise((resolve) => setTimeout(resolve, 1));
            return before + between + id();
        };
        const a = requests.run({ id: "a" }, wait);
        const b = requests.run({ id: "b" }, wait);
        requests.run({ id: "c" }, open);
        return `${await a},${await b},${id()}`;
    }

    bound(): string {
        const later = requests.run({ id: "a" }, () => AsyncLocalStorage.bind(id));
        const snapshot = requests.run({ id: "b" }, () => AsyncLocalStorage.snapshot());
        const resource = requests.run({ id: "r" }, () => new AsyncResource("task"));
        return [later(), requests.run({ id: "x" }, later), snapshot(id), resource.runInAsyncScope(id), resource.bind(id)(), resource.type, id()].join(",");
    }

    refused(): string {
        try {
            (requests as any).enterWith({ id: "x" });
            return "entered";
        } catch (e) {
            return (e as Error).message;
        }
    }
}
''', [:])
        def stores = getBean(context, "app.Stores")

        expect: "a store is that of the innermost run, gone after it, and gone inside exit"
        stores.plain() == "none,aba,none,null,3,requests,0,3,true"

        and: "each of two calls that waited for one promise has its own store, and the call that made them has none"
        stores.shared().toCompletableFuture().get(10, TimeUnit.SECONDS) == "aaa,bbb,none"

        and: "a function that is bound, a snapshot and a resource call with the context they were made in"
        stores.bound() == "a,a,b,r,r,task,none"

        and: "what sets a store for whatever runs next is not there, and says so"
        stores.refused() == "node:async_hooks has no AsyncLocalStorage.enterWith, which sets a store for whatever runs next: a store is set for a function, with run " +
            "in Micronaut: the module is a subset written for the run time, and there is no Node.js"

        cleanup:
        context?.close()
    }
}
