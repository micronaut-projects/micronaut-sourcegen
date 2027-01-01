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

import io.micronaut.sourcegen.KotlinCompileAssertions.invokeRun
import io.micronaut.sourcegen.KotlinCompileAssertions.outcomeOf
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.function.ThrowingSupplier
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.math.BigDecimal
import java.time.Duration
import java.util.Arrays
import java.util.concurrent.atomic.AtomicInteger
import javax.lang.model.element.Modifier

/**
 * Casts the JVM checks are checked in Kotlin too, where the value is only checked for a type, stored in an array, or is
 * a result of a switch. Every program is compiled and run.
 */
class CheckedCastTest {

    /** The cast throws before the value is checked for a type. */
    @Test
    fun castIsCheckedBeforeTheTypeOfItsValue() {
        val instance = { type: TypeDef, checked: ClassTypeDef, value: Any -> outcomeOf {
            runMethod("test.Checked", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT), value) { _, (operand) -> operand.cast(type).instanceOf(checked).returning() }
        } }
        assertEquals(listOf(true, FAILED), listOf(5, "a").map { instance(NUMBER, NUMBER, it) })
        assertEquals(listOf(true, false, FAILED), listOf(5, 6L, "a").map { instance(NUMBER, INTEGER, it) })
        // No value is of both types, which Kotlin rejects without a cast to Any
        assertEquals(listOf(false, FAILED), listOf(5, "a").map { instance(INTEGER, STRING, it) })
    }

    /** A box converted to another is of the type it is converted to. */
    @Test
    fun convertedBoxIsCheckedForItsType() {
        for ((checked, expected) in mapOf(ClassTypeDef.of(Long::class.javaObjectType) to true, INTEGER to false, NUMBER to true)) {
            assertEquals(expected, runMethod("test.Converted", TypeDef.Primitive.BOOLEAN, listOf(INTEGER), 5) { _, (integer) ->
                integer.cast(TypeDef.of(Long::class.javaObjectType)).instanceOf(checked).returning()
            })
        }
    }

    /** The null of a value passes a cast, and is of no type. */
    @Test
    fun nullPassesACastWhoseValueIsChecked() {
        for ((value, expected) in mapOf("a" to FAILED, 5 to true, null to false)) {
            assertEquals(expected, outcomeOf { runMethod("test.OfNull", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT.makeNullable()), value) { _, (operand) ->
                operand.cast(NUMBER).instanceOf(NUMBER).returning()
            } })
            assertEquals(expected, outcomeOf { runMethod("test.OfNullConditional", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT.makeNullable()), true, value) { _, (flag, operand) ->
                ExpressionDef.IfElse(flag.isTrue, operand, constant("b"), TypeDef.OBJECT).cast(NUMBER).instanceOf(NUMBER).returning()
            } })
        }
    }

    /** A cast that is known to succeed is not written, so that the value is smart cast. */
    @Test
    fun castThatSucceedsIsNotChecked() {
        assertEquals("return `value` is String", writeBody(TypeDef.Primitive.BOOLEAN, STRING.makeNullable()) { _, (value) ->
            value.cast(TypeDef.OBJECT).instanceOf(STRING).returning()
        })
        assertEquals("return `value` is Int", writeBody(TypeDef.Primitive.BOOLEAN, INTEGER) { _, (value) -> value.cast(NUMBER).instanceOf(INTEGER).returning() })
        assertEquals("return (`value` as Number) is Int", writeBody(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT) { _, (value) ->
            value.cast(NUMBER).instanceOf(INTEGER).returning()
        })
    }

    /** A type that is not compiled yet can be any, so that its cast is checked. */
    @Test
    fun castToAGeneratedTypeIsChecked() {
        val generated = ClassTypeDef.of("test.OfGenerated")
        for ((checked, expected) in mapOf(generated to FAILED, STRING to FAILED)) {
            assertEquals(expected, outcomeOf { runMethod("test.OfGenerated", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT), "a") { _, (operand) ->
                operand.cast(generated).instanceOf(checked).returning()
            } })
        }
        for ((value, expected) in mapOf("a" to false, 5 to FAILED)) {
            assertEquals(expected, outcomeOf { runMethod("test.OfGenerated", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT), value) { _, (operand) ->
                operand.cast(STRING).instanceOf(generated).returning()
            } })
        }
    }

    /** Kotlin leaves the last cast of an element out, which is no other exception, or none where the array takes any value. */
    @Test
    fun elementOfAnArrayIsCast() {
        val types = mapOf<TypeDef, Any>(NUMBER to 5, INTEGER to 5, STRING to "a", STRING.array() to arrayOf("a"))
        for ((type, valid) in types) {
            for (component in listOf(TypeDef.OBJECT, type, TypeDef.OBJECT.makeNullable(), type.makeNullable())) {
                val array = { value: Any -> outcomeOf { runMethod("test.Element", TypeDef.OBJECT, listOf(TypeDef.OBJECT), value) { _, (operand) ->
                    component.array().instantiate(operand.cast(type), operand.cast(type)).returning()
                } } }
                assertEquals(FAILED, array(java.time.Duration.ZERO), "$type in an array of $component")
                val elements = array(valid)
                assertEquals(listOf(valid, valid), (elements as Array<*>).toList())
            }
        }
        // The element is of a type of its own
        assertEquals(FAILED, outcomeOf { runMethod("test.Wider", NUMBER.array(), listOf(TypeDef.OBJECT), 6L) { _, (operand) ->
            NUMBER.array().instantiate(operand.cast(INTEGER)).returning()
        } })
    }

    /** One of varargs is an element too. */
    @Test
    fun elementOfVarargsIsCast() {
        val list = { value: Any -> outcomeOf { runMethod("test.Varargs", TypeDef.of(List::class.java), listOf(TypeDef.OBJECT), value) { _, (operand) ->
            ClassTypeDef.of(Arrays::class.java).invokeStatic("asList", listOf(TypeDef.OBJECT.array()), TypeDef.of(List::class.java), operand.cast(NUMBER)).returning()
        } } }
        assertEquals(listOf(5), list(5))
        assertEquals(FAILED, list("a"))
        // The method results in a list of the type of its elements, which can be null
        for (type in listOf(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable())) {
            for ((value, expected) in mapOf("a" to listOf("a"), 5 to FAILED)) {
                assertEquals(expected, outcomeOf { runMethod("test.VarargsOfStrings", STRINGS, listOf(type), value) { _, (operand) ->
                    ClassTypeDef.of(Arrays::class.java).invokeStatic("asList", listOf(TypeDef.OBJECT.array()), STRINGS, operand.cast(STRING)).returning()
                } })
            }
        }
    }

    /** An element whose cast cannot fail is written as it is. */
    @Test
    fun elementThatIsOfItsTypeIsNotCastAgain() {
        assertEquals("return arrayOf<Any>(`value` as Any, 5 as Number)", writeBody(TypeDef.OBJECT.array(), STRING) { _, (value) ->
            TypeDef.OBJECT.array().instantiate(value.cast(TypeDef.OBJECT), constant(5).cast(NUMBER)).returning()
        })
    }

    /** A result of a switch is cast to its type, as a result of a conditional is. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun resultIsCastToTheTypeOfTheSwitch(composition: Composition) {
        val types = mapOf(NUMBER to 5, INTEGER to 5, ClassTypeDef.of(Long::class.javaObjectType) to 6L, STRING to "a", STRINGS to listOf("a"))
        for ((type, valid) in types) {
            val run = { value: Any -> outcomeOf { runMethod("test.Result", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT), true, value) { _, (flag, operand) ->
                composition.of(flag, operand, type).returning()
            } } }
            assertEquals(valid, run(valid), "$type")
            assertEquals(FAILED, run(2.5.takeIf { type != NUMBER } ?: "b"), "$type")
        }
    }

    /** A type that is not compiled yet is cast to as well. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun resultIsCastToAGeneratedType(composition: Composition) {
        val generated = ClassTypeDef.of("test.GeneratedResult")
        for (type in listOf(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable())) {
            val run = { given: Any?, value: (ExpressionDef, ExpressionDef) -> ExpressionDef -> outcomeOf {
                runMethod(generated.name, type, listOf(TypeDef.Primitive.BOOLEAN, type), true, given) { self, (flag, operand) ->
                    composition.of(flag, value(self, operand), generated).returning()
                }
            } }
            assertEquals(FAILED, run("a") { _, operand -> operand })
            assertEquals(generated.name, run("a") { self, _ -> self.cast(TypeDef.OBJECT) }?.javaClass?.name)
            if (type.isNullable) {
                assertEquals(null, run(null) { _, operand -> operand })
            }
            // A type that is not compiled yet is none of a value's of another type
            assertEquals(FAILED, outcomeOf { runMethod(generated.name, type, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.of(CharSequence::class.java)), true, "a") { _, (flag, text) ->
                composition.of(flag, text, generated).returning()
            } })
            for ((array, expected) in mapOf(generated.array() to FAILED, STRING.array() to 1)) {
                assertEquals(expected, outcomeOf { runMethod(generated.name, type, listOf(TypeDef.Primitive.BOOLEAN, type), true, arrayOf("a")) { _, (flag, operand) ->
                    composition.of(flag, operand, array).returning()
                } }.let { if (it is Array<*>) it.size else it }, "$array")
            }
        }
    }

    /** Kotlin smart casts what all the results of a switch cast: the type of the model selects the overload of a call that follows. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun castResultSelectsNoOverload(composition: Composition) {
        val overloads = ClassTypeDef.of(Overloads::class.java)
        assertEquals("Object", runMethod("test.SmartCast", STRING, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT), true, "a") { _, (flag, operand) ->
            StatementDef.multi(
                overloads.invokeStatic("select", listOf(TypeDef.OBJECT), STRING, composition.of(flag, operand, STRING)),
                overloads.invokeStatic("select", listOf(TypeDef.OBJECT), STRING, operand).returning()
            )
        })
    }

    /** A primitive and a constant typed as an Object are results of another type as well. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun numberIsCastToTheTypeOfTheSwitch(composition: Composition) {
        val run = { type: TypeDef, result: (ExpressionDef) -> ExpressionDef -> outcomeOf {
            runMethod("test.Number", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.INT), true, 5) { _, (flag, integer) ->
                composition.of(flag, result(integer), type).returning()
            }
        } }
        assertEquals(FAILED, run(STRING) { it })
        assertEquals(FAILED, run(STRING) { ExpressionDef.Constant(TypeDef.OBJECT, 5) })
        for (type in listOf(NUMBER, INTEGER)) {
            assertEquals(5, run(type) { ExpressionDef.Constant(TypeDef.OBJECT, 5) })
            // The switch is of a number, which a method of one is called on
            assertEquals(6, outcomeOf { runMethod("test.Called", TypeDef.Primitive.INT, listOf(TypeDef.Primitive.BOOLEAN), true) { _, (flag) ->
                composition.of(flag, ExpressionDef.Constant(TypeDef.OBJECT, 5), type).invoke("intValue", TypeDef.Primitive.INT)
                    .math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(1)).returning()
            } })
        }
    }

    /** A box is converted to the one of the switch, or to its primitive, which a string is not. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun boxIsConvertedToTheTypeOfTheSwitch(composition: Composition) {
        val long = TypeDef.of(Long::class.javaObjectType)
        for ((type, expected) in mapOf(long to 5L, TypeDef.Primitive.LONG to 5L, TypeDef.of(Double::class.javaObjectType) to 5.0, INTEGER to 5, TypeDef.Primitive.INT to 5)) {
            for ((value, outcome) in mapOf(5 to expected, null to if (type == INTEGER) null else NullPointerException::class.java)) {
                assertEquals(outcome, outcomeOf { runMethod("test.Box", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, value) { _, (flag, integer) ->
                    composition.of(flag, integer, type).returning()
                } }, "$type")
            }
        }
        assertEquals(FAILED, outcomeOf { runMethod("test.NoNumber", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, STRING), true, "a") { _, (flag, string) ->
            composition.of(flag, string, TypeDef.Primitive.INT).returning()
        } })
    }

    /** The first of two casts is checked before the second converts the value. */
    @Test
    fun castIsCheckedBeforeItIsConverted() {
        val long = ClassTypeDef.of(Long::class.javaObjectType)
        for ((value, expected) in mapOf(5 to 5L, 6L to FAILED, "a" to FAILED)) {
            val run = { name: String, returns: TypeDef, body: (ExpressionDef) -> ExpressionDef -> outcomeOf {
                runMethod(name, returns, listOf(TypeDef.OBJECT), value) { _, (operand) -> body(operand.cast(INTEGER).cast(long)).returning() }
            } }
            assertEquals(expected, run("test.Converted", TypeDef.OBJECT) { it })
            assertEquals(if (expected == 5L) true else FAILED, run("test.ConvertedNumber", TypeDef.Primitive.BOOLEAN) { it.instanceOf(NUMBER) })
            assertEquals(if (expected == 5L) false else FAILED, run("test.ConvertedInteger", TypeDef.Primitive.BOOLEAN) { it.instanceOf(INTEGER) })
            assertEquals(if (expected == 5L) listOf<Any>(5L) else FAILED,
                (run("test.ConvertedElement", TypeDef.OBJECT) { TypeDef.OBJECT.array().instantiate(it) }).let { if (it is Array<*>) it.toList() else it })
        }
        // The first cast of a primitive is left out
        for ((type, expected) in mapOf(INTEGER to 1L, TypeDef.Primitive.INT to 257L)) {
            assertEquals(expected, runMethod("test.Narrowed", TypeDef.OBJECT, listOf(type), 257) { _, (number) ->
                number.cast(ClassTypeDef.of(Byte::class.javaObjectType)).cast(long).returning()
            })
        }
    }

    /** Both of two casts are checked: the Java generator leaves the first out, so that the differential suite cannot compare them. */
    @Test
    fun eachOfTwoCastsIsChecked() {
        val types = listOf(Any::class, Number::class, Int::class, Long::class, String::class, CharSequence::class, List::class).map { it.javaObjectType }
        for (first in types) {
            for (second in types) {
                val cast = { operand: ExpressionDef -> operand.cast(ClassTypeDef.of(first)).cast(ClassTypeDef.of(second)) }
                val method = { name: String, returns: TypeDef, body: (ExpressionDef) -> ExpressionDef ->
                    MethodDef.builder(name).addModifiers(Modifier.PUBLIC).returns(returns).addParameter("p0", TypeDef.OBJECT)
                        .build { _, (operand) -> body(cast(operand)).returning() }
                }
                val casts = ClassDef.builder("test.Casts").addModifiers(Modifier.PUBLIC)
                    .addMethod(method("run", TypeDef.OBJECT) { it })
                    .addMethod(method("isNumber", TypeDef.Primitive.BOOLEAN) { it.instanceOf(NUMBER) })
                    .build()
                KotlinCompileAssertions.compile(casts).use { loader ->
                    val instance = KotlinCompileAssertions.newInstance(loader, casts)
                    val outcome = { name: String, value: Any -> outcomeOf { instance.javaClass.getMethod(name, Any::class.java).invoke(instance, value) } }
                    for (value in listOf(5, 6L, "a", StringBuilder("a"), listOf("a"))) {
                        // One box is converted to another
                        val converted = when {
                            value is Int && first == Int::class.javaObjectType && second == Long::class.javaObjectType -> value.toLong()
                            value is Long && first == Long::class.javaObjectType && second == Int::class.javaObjectType -> value.toInt()
                            else -> value
                        }
                        val passes = first.isInstance(value) && second.isInstance(converted)
                        val name = "$value to ${first.simpleName} and to ${second.simpleName}"
                        assertEquals(if (passes) converted else FAILED, outcome("run", value), name)
                        assertEquals(if (passes) value is Number else FAILED, outcome("isNumber", value), "$name, checked for Number")
                    }
                }
            }
        }
    }

    /** A null passes every cast where the result can be null, also one to a type that is not nullable. */
    @Test
    fun nullPassesTheCasts() {
        val nullable = TypeDef.OBJECT.makeNullable()
        val casts = listOf<(ExpressionDef) -> ExpressionDef>(
            { it.cast(STRING) },
            { it.cast(STRING).cast(TypeDef.OBJECT) },
            { it.cast(STRING).cast(nullable) },
            { it.cast(STRING.makeNullable()).cast(nullable) }
        )
        for (cast in casts) {
            for ((value, expected) in mapOf(null to null, "a" to "a", 5 to FAILED)) {
                assertEquals(expected, outcomeOf {
                    runMethod("test.Nulls", nullable, listOf(nullable), value) { _, (operand) -> cast(operand).returning() }
                })
                assertEquals(expected, outcomeOf {
                    runMethod("test.Nulls", nullable, listOf(nullable), value) { _, (operand) ->
                        val local = VariableDef.Local("local", nullable)
                        StatementDef.multi(StatementDef.DefineAndAssign(local, cast(operand)), local.returning())
                    }
                })
            }
        }
    }

    /** A cast to a type variable is checked for its bound, also where the variable is only named. */
    @Test
    fun castToATypeVariableIsChecked() {
        val declared = TypeDef.TypeVariable("T", listOf(NUMBER))
        val run = { returns: TypeDef, value: Any, body: (ExpressionDef) -> ExpressionDef -> outcomeOf {
            val method = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(returns).addTypeVariable(declared)
                .addParameter("p0", TypeDef.OBJECT).build { _, (operand) -> body(operand).returning() }
            invokeRun(ClassDef.builder("test.Bound").addModifiers(Modifier.PUBLIC).addMethod(method).build(), value)
        } }
        for (variable in listOf(declared, TypeDef.TypeVariable("T"))) {
            for ((value, passes) in mapOf(5 to true, "a" to false)) {
                for (cast in listOf<(ExpressionDef) -> ExpressionDef>({ it.cast(variable) }, { it.cast(variable).cast(TypeDef.OBJECT) })) {
                    assertEquals(if (passes) true else FAILED, run(TypeDef.Primitive.BOOLEAN, value) { cast(it).instanceOf(NUMBER) })
                    assertEquals(if (passes) value else FAILED, run(TypeDef.OBJECT, value) { cast(it) })
                }
                for (composition in compositions()) {
                    assertEquals(if (passes) value else FAILED, run(variable, value) { composition.of(ExpressionDef.trueValue(), it, variable) }, composition.toString())
                }
            }
        }
    }

    /** So is one to an array of a type variable. */
    @Test
    fun castToAnArrayOfATypeVariableIsChecked() {
        val declared = TypeDef.TypeVariable("T", listOf(NUMBER))
        val objects = TypeDef.OBJECT.array()
        for (variable in listOf(declared, TypeDef.TypeVariable("T"))) {
            for ((value, expected) in mapOf(arrayOf<Number>(5) to true, arrayOf("a") to FAILED)) {
                assertEquals(expected, outcomeOf {
                    val method = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.BOOLEAN).addTypeVariable(declared)
                        .addParameter("p0", objects).build { _, (operand) -> operand.cast(variable.array()).instanceOf(TypeDef.OBJECT).returning() }
                    invokeRun(ClassDef.builder("test.Bound").addModifiers(Modifier.PUBLIC).addMethod(method).build(), value)
                })
            }
        }
    }

    /** A char is no Number, though it is converted to one. */
    @Test
    fun castOfACharToANumberIsChecked() {
        val character = ClassTypeDef.of(Char::class.javaObjectType)
        for (value in listOf('A', 5)) {
            assertEquals(FAILED, outcomeOf { runMethod("test.Char", TypeDef.Primitive.INT, listOf(TypeDef.OBJECT), value) { _, (operand) ->
                operand.cast(character).cast(NUMBER).cast(TypeDef.Primitive.INT).returning()
            } })
        }
        assertEquals(FAILED, outcomeOf { runMethod("test.Char", TypeDef.Primitive.INT, listOf(character), 'A') { _, (operand) ->
            operand.cast(TypeDef.OBJECT).cast(NUMBER).cast(TypeDef.Primitive.INT).returning()
        } })
    }

    /** The box of a number is no null, so that its cast is written where none is taken. */
    @ParameterizedTest
    @MethodSource("compositions")
    fun boxIsCastWhereNoNullIsTaken(composition: Composition) {
        val five = ClassTypeDef.of(Int::class.javaObjectType).invokeStatic("valueOf", INTEGER, constant(5))
        for (box in listOf<(ExpressionDef) -> ExpressionDef>({ five }, { it })) {
            for (flag in listOf(true, false)) {
                assertEquals(FAILED, outcomeOf { runMethod("test.NoNull", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), flag, 5) { _, (condition, parameter) ->
                    val local = VariableDef.Local("chosen", STRING)
                    StatementDef.multi(StatementDef.DefineAndAssign(local, composition.of(condition, box(parameter), STRING)), local.returning())
                } })
                assertEquals(FAILED, outcomeOf { runMethod("test.NoNull", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), flag, 5) { _, (condition, parameter) ->
                    composition.of(condition, box(parameter), STRING).returning()
                } })
                assertEquals(FAILED, outcomeOf { runTaking(flag, 5) { condition, parameter -> composition.of(condition, box(parameter), STRING) } })
            }
        }
    }

    /** A case that yields early is typed as nullable where the null of a result passes its cast. */
    @Test
    fun nullableResultOfALambdaIsCast() {
        val text = ClassTypeDef.of(CharSequence::class.java).makeNullable()
        for ((value, expected) in mapOf("a" to "a", StringBuilder("a") to FAILED)) {
            assertEquals(expected, outcomeOf { runMethod("test.Lambda", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, text), true, value) { _, (flag, sequence) ->
                val yielding = ExpressionDef.SwitchYieldCase(STRING, StatementDef.multi(
                    flag.isTrue.doIf(sequence.returning()), ExpressionDef.Constant(TypeDef.OBJECT, "b").returning()))
                val local = VariableDef.Local("chosen", STRING)
                StatementDef.multi(StatementDef.DefineAndAssign(local, switched(flag, yielding, constant("c"), STRING)), local.returning())
            } })
        }
    }

    /** Runs a method that passes a value to one of the same class, which takes no null. */
    private fun runTaking(flag: Boolean, box: Int, value: (ExpressionDef, ExpressionDef) -> ExpressionDef): Any? {
        val take = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT).addParameter("p0", TypeDef.OBJECT)
            .build { _, (operand) -> operand.returning() }
        val run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
            .addParameter("p0", TypeDef.Primitive.BOOLEAN).addParameter("p1", INTEGER)
            .build { self, (condition, parameter) -> self.invoke(take, value(condition, parameter)).returning() }
        return invokeRun(ClassDef.builder("test.Taking").addModifiers(Modifier.PUBLIC).addMethod(take).addMethod(run).build(), flag, box)
    }

    /** The null of a box passes the cast of a result, where it is an element of varargs. */
    @ParameterizedTest
    @MethodSource("compositions")
    fun nullOfABoxPassesTheCastOfAnElement(composition: Composition) {
        for ((value, expected) in mapOf(null to listOf(null), 5 to FAILED)) {
            assertEquals(expected, outcomeOf { runMethod("test.Elements", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, value) { _, (flag, box) ->
                ClassTypeDef.of(Arrays::class.java).invokeStatic("asList", listOf(TypeDef.OBJECT.array()), TypeDef.of(List::class.java), listOf(composition.of(flag, box, STRING))).returning()
            } })
        }
    }

    /** A long chain of casts is written in no time. */
    @Test
    fun chainOfCastsIsReadOnce() {
        val chain = { operand: ExpressionDef -> (1..40).fold(operand.cast(STRING) as ExpressionDef) { cast, i -> cast.cast(if (i % 2 == 0) TypeDef.OBJECT else TypeDef.of(CharSequence::class.java)) } }
        for ((value, expected) in mapOf("a" to "a", StringBuilder("a") to FAILED)) {
            assertEquals(expected, assertTimeoutPreemptively(Duration.ofMinutes(1), ThrowingSupplier {
                outcomeOf { runMethod("test.Chain", TypeDef.OBJECT, listOf(TypeDef.OBJECT), value) { _, (operand) -> chain(operand).returning() } }
            }))
        }
    }

    /** The first of two casts is checked, whatever the second is to. */
    @Test
    fun castBelowAnotherIsChecked() {
        val run = { value: Any?, type: TypeDef, body: (ExpressionDef) -> ExpressionDef -> outcomeOf {
            runMethod("test.Nested", type, listOf(TypeDef.OBJECT.makeNullable()), value) { _, (operand) -> body(operand).returning() }
        } }
        val number = ClassTypeDef.of(Number::class.java)
        for ((value, expected) in mapOf("a" to false, 5 to FAILED)) {
            assertEquals(expected, run(value, TypeDef.Primitive.BOOLEAN) { it.cast(STRING).cast(TypeDef.OBJECT).instanceOf(number) })
        }
        for ((value, expected) in mapOf("a" to true, 5 to FAILED, null to false)) {
            assertEquals(expected, run(value, TypeDef.Primitive.BOOLEAN) { it.cast(STRING).cast(TypeDef.OBJECT).instanceOf(STRING) })
        }
        for (boxed in listOf(INTEGER, INTEGER.makeNullable())) {
            for ((value, expected) in mapOf(5 to 5, 6L to FAILED, "a" to FAILED, null to NullPointerException::class.java)) {
                assertEquals(expected, run(value, TypeDef.Primitive.INT) { it.cast(boxed).cast(TypeDef.Primitive.INT) })
            }
        }
        for ((value, expected) in mapOf("a" to "a", StringBuilder("a") to FAILED, null to null)) {
            assertEquals(expected, run(value, TypeDef.OBJECT.makeNullable()) { it.cast(STRING.makeNullable()).cast(ClassTypeDef.of(CharSequence::class.java).makeNullable()) })
            assertEquals(expected?.let { if (it == "a") listOf("a") else it } ?: listOf(null), run(value, TypeDef.OBJECT) {
                TypeDef.OBJECT.makeNullable().array().instantiate(it.cast(STRING.makeNullable()).cast(TypeDef.OBJECT.makeNullable()))
            }.let { if (it is Array<*>) it.toList() else it })
        }
    }

    /** The cast of a box is checked before the box is converted to the one of the switch. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun boxIsCastBeforeItIsConverted(composition: Composition) {
        assertEquals(1L, runMethod("test.NarrowedBox", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, 257) { _, (flag, integer) ->
            composition.of(flag, integer.cast(TypeDef.of(Byte::class.javaObjectType)), TypeDef.of(Long::class.javaObjectType)).returning()
        })
        for (type in listOf(TypeDef.of(Long::class.javaObjectType), TypeDef.Primitive.LONG)) {
            for ((value, expected) in mapOf(5 to 5L, 6L to FAILED, "a" to FAILED, null to NullPointerException::class.java)) {
                // The null of a cast to a type that is nullable is converted, too
                for (operandType in listOf(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable())) {
                    for (castType in listOf(INTEGER, INTEGER.makeNullable())) {
                        assertEquals(expected, outcomeOf { runMethod("test.CastBox", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, operandType), true, value) { _, (flag, operand) ->
                            composition.of(flag, operand.cast(castType), type).returning()
                        } }, "$value as $castType as $type")
                    }
                }
            }
        }
        for (value in listOf(5, "a")) {
            assertEquals(FAILED, outcomeOf { runMethod("test.CastString", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT), true, value) { _, (flag, operand) ->
                composition.of(flag, operand.cast(STRING), TypeDef.Primitive.INT).returning()
            } })
        }
        // A number of any type is unboxed: an atomic one is not comparable
        for ((type, value) in listOf(BigDecimal::class to BigDecimal(5), Comparable::class to BigDecimal(5), Number::class to AtomicInteger(5))) {
            for ((given, expected) in listOf(value to 5, "a" to FAILED, null to NullPointerException::class.java, (if (type == Comparable::class) AtomicInteger(5) else true) to FAILED)) {
                for (castType in ClassTypeDef.of(type.java).let { listOf(it, it.makeNullable()) }) {
                    assertEquals(expected, outcomeOf { runMethod("test.CastNumber", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT.makeNullable()), true, given) { _, (flag, operand) ->
                        composition.of(flag, operand.cast(castType), TypeDef.Primitive.INT).returning()
                    } }, "$given as $castType")
                }
            }
        }
    }

    /** The null of a result passes its cast. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("compositions")
    fun nullResultPassesItsCast(composition: Composition) {
        for ((value, expected) in mapOf(5 to 5, "a" to FAILED, null to null)) {
            assertEquals(expected, outcomeOf { runMethod("test.OfNull", TypeDef.OBJECT.makeNullable(), listOf(TypeDef.Primitive.BOOLEAN, TypeDef.OBJECT.makeNullable()), true, value) { _, (flag, operand) ->
                composition.of(flag, operand, NUMBER.makeNullable()).returning()
            } })
        }
        // A conditional has the null
        for ((first, expected) in mapOf(true to 5, false to null)) {
            assertEquals(expected, outcomeOf { runMethod("test.OfNullLiteral", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.BOOLEAN), true, first) { _, (flag, second) ->
                composition.of(flag, ExpressionDef.IfElse(second.isTrue(), constant(5), ExpressionDef.nullValue(), TypeDef.OBJECT), NUMBER).returning()
            } })
        }
        // Nothing says that the result of a Java method can be null
        assertEquals(null, outcomeOf { runMethod("test.OfJavaNull", TypeDef.OBJECT.makeNullable(), listOf(TypeDef.Primitive.BOOLEAN), true) { _, (flag) ->
            composition.of(flag, ClassTypeDef.of(System::class.java).invokeStatic("getProperty", listOf(STRING), STRING, constant("test.none")), NUMBER).returning()
        } })
        // The model does not say that the box can be null
        for (value in listOf(5, null)) {
            assertEquals(value, outcomeOf { runMethod("test.OfNullBox", TypeDef.OBJECT, listOf(TypeDef.Primitive.BOOLEAN, INTEGER), true, value) { _, (flag, integer) ->
                composition.of(flag, integer.cast(TypeDef.OBJECT), NUMBER).returning()
            } })
        }
    }

    /** A value of a type, one of which is the result where the flag is set. */
    class Composition(private val name: String, val of: (ExpressionDef, ExpressionDef, TypeDef) -> ExpressionDef) {
        override fun toString(): String = name
    }

    /** Overloads a cast selects from. */
    object Overloads {
        @JvmStatic
        fun select(value: Any): String = "Object"

        @JvmStatic
        fun select(value: String): String = "String"
    }

    companion object {

        private val FAILED = ClassCastException::class.java
        private val NUMBER = ClassTypeDef.of(Number::class.java)
        private val INTEGER = ClassTypeDef.of(Int::class.javaObjectType)
        private val STRING = ClassTypeDef.of(String::class.java)
        private val STRINGS = TypeDef.parameterized(List::class.java, String::class.java)

        private fun switched(flag: ExpressionDef, result: ExpressionDef, other: ExpressionDef, type: TypeDef) =
            flag.asExpressionSwitch(type, mapOf(ExpressionDef.trueValue() to result), other)

        @JvmStatic
        fun compositions() = listOf(
            Composition("conditional") { flag, result, type -> ExpressionDef.IfElse(flag.isTrue, result, result, type) },
            Composition("case") { flag, result, type -> switched(flag, result, result, type) },
            Composition("default case") { flag, result, type -> switched(flag.isFalse, result, result, type) },
            Composition("case that yields") { flag, result, type ->
                switched(flag, ExpressionDef.SwitchYieldCase(type, flag.newLocal("local") { result.returning() }), result, type)
            },
            Composition("case that yields early") { flag, result, type ->
                switched(flag, ExpressionDef.SwitchYieldCase(type, StatementDef.multi(flag.isTrue.doIf(result.returning()), result.returning())), result, type)
            },
            Composition("case of a type of its own") { flag, result, type ->
                switched(flag, ExpressionDef.SwitchYieldCase(result.type(), flag.newLocal("local") { result.returning() }), result, type)
            },
            Composition("case of a type of its own that yields early") { flag, result, type ->
                switched(flag, ExpressionDef.SwitchYieldCase(result.type(), StatementDef.multi(flag.isTrue.doIf(result.returning()), result.returning())), result, type)
            }
        )
    }
}
