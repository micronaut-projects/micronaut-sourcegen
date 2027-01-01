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

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN", "UNCHECKED_CAST")
internal class DelegateRankingTest {

    @Test
    fun test() {
        val ranking: Ranking<Int> = object : RankingDelegate<Int>(Same()) {}

        assertEquals(5, ranking.rank(5 as java.lang.Comparable<out Number>))
        assertEquals(6, ranking.order(6 as java.lang.Comparable<out Int>))
        assertEquals("a", ranking.keep("a"))
    }

    private class Same<T> : Ranking<T> {

        override fun rank(value: java.lang.Comparable<out Number>): java.lang.Comparable<out Number> = value

        override fun order(value: java.lang.Comparable<out T>): java.lang.Comparable<out T> = value

        override fun keep(value: Comparable<*>): Comparable<*> = value
    }
}
