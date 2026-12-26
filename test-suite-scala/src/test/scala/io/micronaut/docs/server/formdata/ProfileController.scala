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
package io.micronaut.docs.server.formdata

import io.micronaut.context.annotation.Requires
// tag::imports[]
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Part
import io.micronaut.http.annotation.Post
import io.micronaut.http.form.FileUpload
import io.micronaut.http.form.FormData
import io.micronaut.http.form.FormPart
import io.micronaut.http.form.FormParts

import java.nio.file.Files
import java.nio.file.Path
import java.util.List as JList
import java.util.Optional
import java.util.UUID
import java.util.concurrent.CompletionStage
import scala.jdk.OptionConverters.*
// end::imports[]

@Requires(property = "spec.name", value = "ProfileControllerTest")
// tag::class[]
@Controller(value = "/profile", consumes = Array(MediaType.MULTIPART_FORM_DATA))
class ProfileController:

  private val uploads = Files.createTempDirectory("uploads")

  private def newUpload(): Path = uploads.resolve(UUID.randomUUID().toString)
// end::class[]

  // tag::formData[]
  @Post("/form")
  def form(form: FormData): CompletionStage[String] = // <1>
    val name = form.getString("name") // <2>
    val age = form.getInt("age", 18) // <3>
    val avatar = form.getFile("avatar") // <4>
    avatar.bytes(64 * 1024) // <5>
      .thenApply(bytes => s"$name ($age) sent ${avatar.fileName()} of ${bytes.length} bytes")
  // end::formData[]

  // tag::arguments[]
  @Post("/arguments")
  def arguments(
      name: String, // <1>
      @Part("avatar") picture: FileUpload, // <2>
      cover: Optional[FileUpload], // <3>
      documents: JList[FileUpload] // <4>
  ): CompletionStage[String] =
    picture.transferTo(newUpload()) // <5>
      .thenApply { _ =>
        val withCover = cover.toScala.fold("without a cover")(file => s"with ${file.fileName()}")
        s"$name sent ${picture.fileName()} $withCover and ${documents.size} documents"
      }
  // end::arguments[]

  // tag::formPart[]
  @Post("/video")
  def video(
      title: String, // <1>
      video: FormPart // <2>
  ): CompletionStage[String] =
    video.transferTo(newUpload()) // <3>
      .thenApply(_ => s"$title stored ${video.fileName()}")
  // end::formPart[]

  // tag::formParts[]
  @Post("/parts")
  def parts(parts: FormParts): CompletionStage[String] = // <1>
    val summary = StringBuilder()
    parts.forEach { part => // <2>
      if part.isFile then
        part.transferTo(newUpload()) // <3>
          .thenRun(() => summary.append(s"${part.name()} stored, "))
      else
        part.text(1024) // <4>
          .thenAccept(value => summary.append(s"${part.name()}=$value, "))
    }.thenApply(_ => summary.toString) // <5>
  // end::formParts[]
// tag::endclass[]
// end::endclass[]
