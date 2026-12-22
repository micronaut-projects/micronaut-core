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
package io.micronaut.inject.annotation.dollarname;

import jakarta.inject.Singleton;

/**
 * A bean whose metadata holds the class value of an array of more than one dimension, of a primitive component, whose
 * binary name spells both in the descriptors of the JVM.
 */
@Singleton
@PricedIn(int[][].class)
public class MultiArrayPricedBean {
}
