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

import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.TypeDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * A conditional or a switch is checked for a type that none of its results has, which Kotlin rejects as always false where it
 * knows the type of the results. Every program is compiled and run.
 */
class ComposedTypeCheckTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun checkIsOfTheResult(composition: Composition) {
        for (type in listOf(TypeDef.OBJECT, TypeDef.of(Number::class.java))) {
            for (checked in CHECKED) {
                for ((name, first, second) in composition.results(type)) {
                    val message = "$name typed $type, checked for ${checked.simpleName}"
                    for ((flag, result) in listOf(true to first, false to second)) {
                        assertEquals(checked.isInstance((result as? ExpressionDef.Constant)?.value), runMethod(
                            "test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN), flag
                        ) { _, (condition) ->
                            composition.of(condition, first, second, type).instanceOf(ClassTypeDef.of(checked)).returning()
                        }, "$message where $flag")
                    }
                }
            }
        }
    }

    /** The type of a result can be the one it is cast to. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun checkIsOfTheCastResult(composition: Composition) {
        val string = TypeDef.of(String::class.java)
        for (checked in CHECKED) {
            assertEquals(checked == String::class.java, runMethod(
                "test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT), true, "a"
            ) { _, (condition, value) ->
                composition.of(condition, value.cast(string), value.cast(string), TypeDef.OBJECT).instanceOf(ClassTypeDef.of(checked)).returning()
            }, checked.simpleName)
            val boxes = listOf(java.lang.Long::class.java, Integer::class.java)
            assertEquals(checked == boxes[0], runMethod(
                "test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.of(boxes[1])), true, 5
            ) { _, (condition, value) ->
                composition.of(condition, value.cast(TypeDef.of(boxes[0])), value.cast(TypeDef.of(boxes[0])), TypeDef.OBJECT).instanceOf(ClassTypeDef.of(checked)).returning()
            }, checked.simpleName)
            assertEquals(checked == boxes[0], runMethod(
                "test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.INT), true, 5
            ) { _, (condition, value) ->
                composition.of(condition, value.cast(TypeDef.Primitive.LONG), value.cast(TypeDef.Primitive.LONG), TypeDef.OBJECT)
                    .instanceOf(ClassTypeDef.of(checked)).returning()
            }, checked.simpleName)
            // The ints of a conditional of a box are converted to it
            assertEquals(checked == boxes[0], runMethod(
                "test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.INT), true, 5
            ) { _, (condition, value) ->
                val converted = composition.of(condition, value, value, TypeDef.of(boxes[0]))
                composition.of(condition, converted, constant(6L), TypeDef.OBJECT).instanceOf(ClassTypeDef.of(checked)).returning()
            }, checked.simpleName)
        }
    }

    class Composition(private val name: String, val of: (ExpressionDef, ExpressionDef, ExpressionDef, TypeDef) -> ExpressionDef) {

        /** Pairs of results, of which a conditional can have both. */
        fun results(type: TypeDef): List<Triple<String, ExpressionDef, ExpressionDef>> = listOf(
            Triple("two ints", constant(5), constant(6)),
            Triple("two longs", constant(5L), constant(6L)),
            Triple("an int and a long", constant(5), constant(6L)),
            Triple("an int and null", constant(5), ExpressionDef.nullValue()),
            Triple("an int and a double", constant(5), constant(2.5))
        ) + if (type == TypeDef.OBJECT) listOf(
            Triple("two strings", constant("a"), constant("b")),
            Triple("a string and an int", constant("a"), constant(5))
        ) else emptyList()

        override fun toString(): String = name
    }

    companion object {

        private val CHECKED: List<Class<*>> = listOf(Integer::class.java, java.lang.Long::class.java, java.lang.Double::class.java, String::class.java)

        @JvmStatic
        fun compositions() = listOf(
            Composition("conditional") { flag, first, second, type -> ExpressionDef.IfElse(flag.isTrue, first, second, type) },
            Composition("switch") { flag, first, second, type -> flag.asExpressionSwitch(type, mapOf(ExpressionDef.trueValue() to first), second) },
            Composition("nested conditional") { flag, first, second, type ->
                ExpressionDef.IfElse(flag.isTrue, ExpressionDef.IfElse(flag.isTrue, first, second, type), second, type)
            },
            Composition("cast conditional") { flag, first, second, type -> ExpressionDef.IfElse(flag.isTrue, first, second, type).cast(TypeDef.OBJECT) },
            Composition("case that yields") { flag, first, second, type ->
                flag.asExpressionSwitch(type, mapOf(ExpressionDef.trueValue() to ExpressionDef.SwitchYieldCase(type, flag.newLocal("local") { first.returning() })), second)
            }
        )
    }
}
