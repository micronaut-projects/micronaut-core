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
package io.micronaut.docs.server.functional

import io.micronaut.http.HttpStatus
import io.micronaut.http.exceptions.HttpStatusException
import jakarta.inject.Singleton

import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletionStage
import java.util.concurrent.atomic.AtomicLong
import scala.collection.concurrent.TrieMap

/** An in-memory repository of the documentation examples. */
@Singleton
class ItemRepository:

  private val items = TrieMap.empty[Long, Item]
  private val ids = AtomicLong()

  def find(id: Long): Item =
    items.getOrElse(id, throw HttpStatusException(HttpStatus.NOT_FOUND, s"No item $id"))

  def save(item: Item): Item =
    val saved = if item.id == 0 then item.copy(id = ids.incrementAndGet()) else item
    items.put(saved.id, saved)
    saved

  def saveAsync(item: Item): CompletionStage[Item] =
    CompletableFuture.completedFuture(save(item))

  def delete(id: Long): Unit = items.remove(id)

  def countAsync(): CompletionStage[Int] =
    CompletableFuture.completedFuture(items.size)
