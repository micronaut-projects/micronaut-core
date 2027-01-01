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

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The hosts of URLs, which are read and written as Node.js reads and writes them.
 */
class JsUrlTest extends AbstractJsApiTest {

    private static final String EXPECTED = "url-hosts.txt";

    private JsBean bean;

    @BeforeEach
    void module() {
        bean = bean("url-hosts.js", "UrlHosts");
    }

    @Test
    void anAddressOfVersion6IsWrittenInItsShortestForm() throws Exception {
        assertReturns(bean, EXPECTED, "addresses");
    }

    @Test
    void whatIsNoAddressOfVersion6IsRefused() throws Exception {
        assertReturns(bean, EXPECTED, "noAddresses");
    }

    @Test
    void aNameIsRefusedForACharacterNoNameHas() throws Exception {
        assertReturns(bean, EXPECTED, "names");
        assertReturns(bean, EXPECTED, "otherSchemes");
    }

    @Test
    void aHostIsReadInTheSameWayWhereverItIsGiven() throws Exception {
        assertReturns(bean, EXPECTED, "assigned");
        assertReturns(bean, EXPECTED, "everywhere");
    }
}
