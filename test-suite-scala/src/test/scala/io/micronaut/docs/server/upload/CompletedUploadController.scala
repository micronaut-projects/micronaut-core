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
package io.micronaut.docs.server.upload

import io.micronaut.context.annotation.Requires
// tag::class[]
import io.micronaut.http.HttpResponse
import io.micronaut.http.MediaType
import io.micronaut.http.annotation.Controller
import io.micronaut.http.annotation.Post
import io.micronaut.http.multipart.CompletedFileUpload
import io.micronaut.scheduling.TaskExecutors
import io.micronaut.scheduling.annotation.ExecuteOn

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Paths

// end::class[]
@Requires(property = "spec.name", value = "UploadControllerSpec")
// tag::class[]
@Controller("/upload")
class CompletedUploadController:

  @Post(value = "/completed", consumes = Array(MediaType.MULTIPART_FORM_DATA), produces = Array(MediaType.TEXT_PLAIN)) // <1>
  @ExecuteOn(TaskExecutors.BLOCKING)
  def uploadCompleted(file: CompletedFileUpload): HttpResponse[String] = // <2>
    try
      val tempFile = File.createTempFile("upload", "temp") // <3>
      val path = Paths.get(tempFile.getAbsolutePath)
      Files.write(path, file.getBytes) // <3>
      HttpResponse.ok("Uploaded")
    catch
      case e: IOException => HttpResponse.badRequest("Upload Failed")
    finally
      file.close()
// end::class[]
