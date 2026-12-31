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

import io.micronaut.sourcegen.KotlinCompileAssertions.compile
import io.micronaut.sourcegen.KotlinCompileAssertions.newInstance
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.TypeDef
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.function.Executable
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import javax.lang.model.element.Modifier

/**
 * A conditional or a switch is checked for a type that none of its results has, which Kotlin rejects as always false where it
 * knows the type of the results. Every program is compiled and run.
 */
class ComposedTypeCheckTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun checkIsOfTheResult(composition: Composition) {
        val checks = mutableListOf<Check>()
        for (type in listOf(TypeDef.OBJECT, TypeDef.of(Number::class.java))) {
            for ((name, first, second) in composition.results(type)) {
                for (checked in CHECKED) {
                    val expected = listOf(first, second).map { checked.isInstance((it as? ExpressionDef.Constant)?.value) }
                    checks.add(Check("$name typed $type, checked for ${checked.simpleName}", listOf(), listOf(), expected[0], expected[1]) { flag, _ ->
                        composition.of(flag, first, second, type).instanceOf(ClassTypeDef.of(checked))
                    })
                }
                // Nothing is known of a class that is generated with this one, and Kotlin knows it
                checks.add(Check("$name typed $type, checked for a generated class", listOf(), listOf(), false, false) { flag, _ ->
                    composition.of(flag, first, second, type).instanceOf(GENERATED.asTypeDef())
                })
            }
        }
        assertChecks(checks)
    }

    /** The type of a result can be the one it is cast to. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun checkIsOfTheCastResult(composition: Composition) {
        val string = TypeDef.of(String::class.java)
        val long = java.lang.Long::class.java
        val checks = (CHECKED + null).flatMap { checked ->
            val type = checked?.let { ClassTypeDef.of(it) } ?: GENERATED.asTypeDef()
            fun check(
                name: String, parameter: TypeDef, argument: Any?, expected: Class<*>?, composed: TypeDef = TypeDef.OBJECT,
                result: (ExpressionDef, ExpressionDef) -> ExpressionDef
            ) = Check("$name, checked for ${type.simpleName}", listOf(parameter), listOf(argument), checked != null && checked == expected, checked != null && checked == expected) { flag, value ->
                val both = result(flag, value[0])
                composition.of(flag, both, both, composed).cast(TypeDef.OBJECT).instanceOf(type)
            }
            listOf(
                check("an Object cast to String", TypeDef.OBJECT, "a", String::class.java) { _, value -> value.cast(string) },
                check("an Integer cast to Long", TypeDef.of(Integer::class.java), 5, long) { _, value -> value.cast(TypeDef.of(long)) },
                check("an int cast to long", TypeDef.Primitive.INT, 5, long) { _, value -> value.cast(TypeDef.Primitive.LONG) },
                check("a Long in one of Long", TypeDef.of(long), 5L, long, TypeDef.of(long)) { _, value -> value },
                check("a long in one of long", TypeDef.Primitive.LONG, 5L, long, TypeDef.Primitive.LONG) { _, value -> value },
                check("an Object in one of String", TypeDef.OBJECT, "a", String::class.java, string) { _, value -> value },
                check("an Object in one of List", TypeDef.OBJECT, listOf("a"), List::class.java, TypeDef.of(List::class.java)) { _, value -> value },
                check("a null in one of a generated class", TypeDef.OBJECT.makeNullable(), null, null, GENERATED.asTypeDef()) { _, value -> value },
                check("a String in one of String", string, "a", String::class.java, string) { _, value -> value },
                check("the ints of a Long", TypeDef.Primitive.INT, 5, long) { flag, value -> composition.of(flag, value, value, TypeDef.of(long)) }
            )
        }
        assertChecks(checks)
    }

    /** Compiles the checks as the methods of one class, and runs each with both flags. */
    private fun assertChecks(checks: List<Check>) {
        val def = ClassDef.builder("test.Checked").addModifiers(Modifier.PUBLIC)
        checks.forEachIndexed { i, check ->
            val method = MethodDef.builder("check$i").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN).addParameter("flag", TypeDef.Primitive.BOOLEAN)
            check.parameters.forEachIndexed { p, type -> method.addParameter("p$p", type) }
            def.addMethod(method.build { _, parameters -> check.body(parameters[0], parameters.drop(1)).returning() })
        }
        compile(def.build(), GENERATED).use { loader ->
            val methods = loader.loadClass("test.Checked").methods.associateBy { it.name }
            val instance = newInstance(loader, def.build())
            assertAll(checks.flatMapIndexed { i, check ->
                listOf(true to check.first, false to check.second).map { (flag, expected) ->
                    Executable { assertEquals(expected, methods.getValue("check$i").invoke(instance, flag, *check.arguments.toTypedArray()), "${check.name} where $flag") }
                }
            })
        }
    }

    /**
     * A check of a value.
     *
     * @property first  Whether it holds where the flag is set
     * @property second Whether it holds where it is not
     */
    private class Check(
        val name: String,
        val parameters: List<TypeDef>,
        val arguments: List<Any?>,
        val first: Boolean,
        val second: Boolean,
        val body: (ExpressionDef, List<ExpressionDef>) -> ExpressionDef
    )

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

        private val GENERATED = ClassDef.builder("test.Generated").addModifiers(Modifier.PUBLIC).build()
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
