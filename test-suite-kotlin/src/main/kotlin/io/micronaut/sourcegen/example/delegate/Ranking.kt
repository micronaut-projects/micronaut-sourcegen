/*
 * Copyright 2017-2023 original authors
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
package io.micronaut.sourcegen.example.delegate

import io.micronaut.sourcegen.annotations.Delegate

/**
 * An interface that names the `Comparable` of Java, whose argument Kotlin's own one does not have, and the one of Kotlin.
 */
@Delegate
@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
interface Ranking<T> {

    fun rank(value: java.lang.Comparable<out Number>): java.lang.Comparable<out Number>

    fun order(value: java.lang.Comparable<out T>): java.lang.Comparable<out T>

    fun keep(value: Comparable<*>): Comparable<*>
}
