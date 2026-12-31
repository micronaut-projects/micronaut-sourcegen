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
package io.micronaut.sourcegen

import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.util.concurrent.atomic.AtomicInteger

/** An element of an array that can be null. Every program is compiled and run. */
class NullableArrayTest {

    /** The element is read, and the null of the array throws. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("arrays")
    fun elementIsRead(array: Read) {
        for (type in listOf(STRINGS.makeNullable(), STRINGS)) {
            val read = { value: Any? -> outcomeOf {
                runMethod("test.Elements", TypeDef.STRING, listOf(type), value) { _, (parameter) -> array.of(parameter).arrayElement(1).returning() }
            } }
            assertEquals("b", read(arrayOf("a", "b")))
            if (type.isNullable) {
                assertEquals(FAILED, read(null))
            }
        }
    }

    /** The index is evaluated before the null of the array throws, as the JVM evaluates it. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("arrays")
    fun indexIsEvaluatedFirst(array: Read) {
        for ((value, expected) in mapOf(arrayOf("a", "b") to "b", null to FAILED)) {
            val counter = AtomicInteger()
            assertEquals(expected, outcomeOf {
                runMethod("test.Elements", TypeDef.STRING, listOf(STRINGS.makeNullable(), COUNTER), value, counter) { _, (parameter, index) ->
                    array.of(parameter).arrayElement(index.invoke("incrementAndGet", TypeDef.Primitive.INT)).returning()
                }
            })
            assertEquals(1, counter.get())
        }
    }

    /** An array of primitives, and one of arrays. */
    @Test
    fun elementOfAnotherTypeIsRead() {
        val read = { type: TypeDef, element: TypeDef, value: Any?, body: (ExpressionDef) -> ExpressionDef -> outcomeOf {
            runMethod("test.Elements", element, listOf(type), value) { _, (parameter) -> body(parameter).returning() }
        } }
        val ints = TypeDef.Primitive.INT.array().makeNullable()
        assertEquals(listOf(5, FAILED), listOf(intArrayOf(5), null).map { read(ints, TypeDef.Primitive.INT, it) { array -> array.arrayElement(0) } })
        for ((value, expected) in mapOf(arrayOf(arrayOf("a")) to "a", null to FAILED)) {
            assertEquals(expected, read(TypeDef.STRING.array(2).makeNullable(), TypeDef.STRING, value) { array -> array.arrayElement(0).arrayElement(0) })
        }
    }

    /** The null of a result that is cast to the array throws as well. */
    @Test
    fun elementOfACastResultIsRead() {
        for ((value, expected) in mapOf(arrayOf("a", "b") to "b", null to FAILED, "a" to ClassCastException::class.java)) {
            for (array in listOf<(ExpressionDef) -> ExpressionDef>(
                { ExpressionDef.IfElse(it.isNull, it, it, STRINGS) },
                { ExpressionDef.constant(1).asExpressionSwitch(STRINGS, mapOf(ExpressionDef.constant(1) to it), it) }
            )) {
                assertEquals(expected, outcomeOf {
                    runMethod("test.Elements", TypeDef.STRING, listOf(TypeDef.OBJECT.makeNullable()), value) { _, (parameter) -> array(parameter).arrayElement(1).returning() }
                })
            }
        }
    }

    /** The null of a constant throws too. */
    @Test
    fun elementOfNullIsRead() {
        val none = ExpressionDef.Constant(STRINGS, null)
        for (array in listOf(none, ExpressionDef.nullValue().cast(STRINGS), ExpressionDef.IfElse(ExpressionDef.trueValue().isTrue, none, none, STRINGS))) {
            assertEquals(FAILED, outcomeOf {
                runMethod("test.Elements", TypeDef.STRING, listOf()) { _, _ -> array.arrayElement(1).returning() }
            })
        }
    }

    /** One that was checked is read without an assertion. */
    @Test
    fun checkedArrayIsNotAsserted() {
        assertEquals("return if (`value` != null) `value`[0] else \"none\"", writeBody(TypeDef.STRING, STRINGS.makeNullable()) { _, (array) ->
            array.isNonNull.doIfElse(array.arrayElement(0), ExpressionDef.constant("none")).returning()
        })
    }

    class Read(private val name: String, val of: (ExpressionDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    companion object {

        private val FAILED = NullPointerException::class.java
        private val STRINGS = TypeDef.STRING.array()
        private val COUNTER = ClassTypeDef.of(AtomicInteger::class.java)

        private fun switched(array: ExpressionDef, type: TypeDef) = switched(array, array, type)

        private fun switched(first: ExpressionDef, second: ExpressionDef, type: TypeDef) =
            ExpressionDef.constant(1).asExpressionSwitch(type, mapOf(ExpressionDef.constant(1) to first), second)

        @JvmStatic
        fun arrays() = listOf(
            Read("parameter") { it },
            Read("cast") { it.cast(TypeDef.OBJECT).cast(STRINGS) },
            Read("nullable cast") { it.cast(TypeDef.OBJECT).cast(STRINGS.makeNullable()) },
            Read("conditional") { ExpressionDef.IfElse(it.isNull, it, it, STRINGS) },
            Read("nullable conditional") { ExpressionDef.IfElse(it.isNull, it, it, STRINGS.makeNullable()) },
            Read("switch") { switched(it, STRINGS) },
            Read("cast conditional of Objects") {
                ExpressionDef.IfElse(it.isNull, it.cast(TypeDef.OBJECT.makeNullable()), it.cast(TypeDef.OBJECT.makeNullable()), STRINGS).cast(STRINGS)
            },
            Read("cast switch of Objects") { switched(it.cast(TypeDef.OBJECT.makeNullable()), STRINGS).cast(STRINGS) },
            Read("cast switch") { switched(it, STRINGS).cast(STRINGS) },
            Read("switch of a cast switch") { switched(switched(it, STRINGS).cast(STRINGS), STRINGS) },
            Read("switch cast to Object and back") { switched(it, STRINGS).cast(TypeDef.OBJECT).cast(STRINGS) },
            Read("nullable switch") { switched(it, STRINGS.makeNullable()) },
            Read("switch of a conditional") { switched(ExpressionDef.IfElse(it.isNull, it, it, STRINGS), STRINGS) },
            Read("conditional of a switch") { ExpressionDef.IfElse(it.isNull, switched(it, STRINGS), switched(it, STRINGS), STRINGS) },
            Read("case that yields") { switched(ExpressionDef.SwitchYieldCase(STRINGS, it.newLocal("local") { local -> local.returning() }), it, STRINGS) },
            Read("case that yields early") { array ->
                switched(ExpressionDef.SwitchYieldCase(STRINGS, StatementDef.multi(array.isNull.doIf(array.returning()), array.returning())), array, STRINGS)
            },
            Read("conditional with null") { ExpressionDef.IfElse(it.isNull, ExpressionDef.nullValue(), it, STRINGS) }
        )
    }
}
