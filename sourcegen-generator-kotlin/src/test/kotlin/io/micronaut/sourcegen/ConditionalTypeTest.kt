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
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.Serializable
import java.util.function.Supplier
import javax.lang.model.element.Modifier

/**
 * The type of a conditional or a switch: the one the model has, and not the one Kotlin infers from its results. Every
 * program is compiled and run, and does what the class the bytecode writers write for the same model does.
 */
class ConditionalTypeTest {

    /**
     * Kotlin gives an integer literal the type of the long, the byte or the short beside it. The model boxes the int as
     * the `Integer` it is.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("integersBesideOtherNumbers")
    fun intBesideAnotherNumberIsAnInteger(case: ResultCase) {
        assertEquals(case.expected, case.run())
    }

    /** What several results have in common is no int, whose `intValue()` would be the value itself. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("numberReceivers")
    fun methodIsCalledOnTheTypeOfTheModel(case: ResultCase) {
        assertEquals(case.expected, case.run())
    }

    /** A member is called on the result that is not null, and the other one throws, as on the JVM. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("receiversOrNull")
    fun memberIsCalledOnAResultThatCanBeNull(case: ResultCase) {
        assertEquals(case.expected, case.run(true))
        assertEquals(NullPointerException::class.java, case.run(false))
    }

    /** The null of a conditional that is cast beside a long, as its int is, passes the cast, also where it is cast to its own type. */
    @Test
    fun nullBesideATypedLiteralIsAResult() {
        for (cast in listOf(false, true)) {
            val result = ResultCase("nested null", TypeDef.OBJECT, 5) { p ->
                val nested = ExpressionDef.IfElse(p[0].isTrue, constant(5), nullValue(), TypeDef.OBJECT)
                ExpressionDef.IfElse(ExpressionDef.trueValue().isTrue, if (cast) nested.cast(TypeDef.OBJECT) else nested, constant(6L), TypeDef.OBJECT)
            }
            assertEquals(5, result.run(true))
            assertEquals(null, result.run(false))
        }
    }

    /** The hash code of a null result is 0, as `Objects.hashCode` says. */
    @Test
    fun hashCodeOfANullResult() {
        val hashCode = ResultCase("hash code", TypeDef.Primitive.INT, 97) { p -> p[0].isTrue.doIfElse(constant("a"), nullValue()).invokeHashCode() }
        assertEquals(97, hashCode.run(true))
        assertEquals(0, hashCode.run(false))
    }

    /** A field of the class being written, read and called on a conditional that results in null. */
    @Test
    fun fieldAndMethodReferenceOfAResultThatCanBeNull() {
        val text = FieldDef.builder("text", TypeDef.STRING).addModifiers(Modifier.PUBLIC).initializer(constant("abc")).build()
        val written = { className: String, argument: Boolean, value: (VariableDef.This, ExpressionDef) -> ExpressionDef ->
            outcomeOf {
                invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC).addField(text)
                    .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("p0", TypeDef.Primitive.BOOLEAN)
                        .returns(TypeDef.OBJECT).build { self, p -> value(self, p[0]).returning() }).build(), argument)
            }
        }
        val length = MethodDef.builder("length").addModifiers(Modifier.PUBLIC).returns(TypeDef.Primitive.INT).build()
        val supplier = TypeDef.parameterized(Supplier::class.java, Int::class.javaObjectType)
        val outcomes = listOf(true, false).map { argument ->
            listOf(
                written("FieldOrNull", argument) { self, flag -> flag.isTrue.doIfElse(self, nullValue()).field(text) },
                written("ReferenceOrNull", argument) { _, flag ->
                    supplier.methodReference(flag.isTrue.doIfElse(constant("abc"), nullValue()), length).invoke("get", TypeDef.OBJECT) })
        }
        assertEquals(listOf(listOf("abc", 3), listOf(NullPointerException::class.java, NullPointerException::class.java)), outcomes)
    }

    /** The casts of an argument to several bounds are no call of a `run` the class declares. */
    @Test
    fun castsToSeveralBoundsInAClassThatDeclaresRun() {
        val single = TypeDef.variable("V", TypeDef.of(Serializable::class.java))
        val several = TypeDef.variable("U", TypeDef.of(CharSequence::class.java), TypeDef.of(Serializable::class.java))
        val call = { name: String, variable: TypeDef.TypeVariable, value: ExpressionDef ->
            ClassTypeDef.of(Bounds::class.java).invokeStatic(MethodDef.builder(name).addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .addTypeVariable(variable).addParameter("value", variable).returns(TypeDef.OBJECT).build(), value)
        }
        val written = { className: String, body: (ExpressionDef) -> StatementDef ->
            val result = TypeDef.variable("R")
            invokeRun(ClassDef.builder("test.$className").addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PRIVATE).addTypeVariable(result)
                    .addParameter("block", TypeDef.parameterized(Supplier::class.java, result)).returns(result)
                    .build { _, _ -> ClassTypeDef.of(IllegalStateException::class.java).instantiate().doThrow() })
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("p0", TypeDef.OBJECT).returns(TypeDef.OBJECT)
                    .build { _, p -> body(p[0]) }).build(), "abc")
        }
        assertEquals("abc", written("CastToBounds") { call("several", several, it).returning() })
        // The first call has cast the parameter to one of the bounds already
        assertEquals("abc", written("SmartCastToBounds") {
            StatementDef.multi(call("single", single, it) as StatementDef, call("several", several, it).returning()) })
    }

    /** A value a method `run` returns, whose parameters are a flag, an int, a long, a byte, a short, a number and an object. */
    class ResultCase(
        private val description: String,
        private val returns: TypeDef,
        val expected: Any?,
        private val value: (List<VariableDef>) -> ExpressionDef
    ) {
        fun run(flag: Boolean = true): Any? = outcomeOf {
            runMethod("test.Results", returns, PARAMETERS, flag, 8, 9L, 10.toByte(), 11.toShort(), 2.5, 12L) { _, p -> value(p).returning() }
        }

        override fun toString() = description
    }

    /** Methods whose argument is inferred. */
    class Bounds {
        companion object {
            @JvmStatic fun <V : Serializable> single(value: V): Any = value
            @JvmStatic fun <U> several(value: U): Any where U : CharSequence, U : Serializable = value
        }
    }

    companion object {

        private val COMPARABLE = TypeDef.of(Comparable::class.java)
        private val NUMBER = TypeDef.of(Number::class.java)
        private val INTEGER = TypeDef.of(Int::class.javaObjectType)
        private val LONG = ClassTypeDef.of(Long::class.javaObjectType)
        private val PARAMETERS = listOf(TypeDef.Primitive.BOOLEAN, TypeDef.Primitive.INT, TypeDef.Primitive.LONG, TypeDef.Primitive.BYTE,
            TypeDef.Primitive.SHORT, NUMBER, TypeDef.OBJECT)
        private val ONE = constant(1)

        private fun typeOf(description: String, value: (List<VariableDef>) -> ExpressionDef) =
            ResultCase("the class of $description", TypeDef.OBJECT, Int::class.javaObjectType) { value(it).invokeGetClass() }

        /** A switch that selects the first result. */
        private fun switched(type: TypeDef, first: ExpressionDef, other: ExpressionDef) = ONE.asExpressionSwitch(type, mapOf(ONE to first), other)

        @JvmStatic
        fun integersBesideOtherNumbers() = listOf(
            typeOf("an int beside a long") { p -> p[0].isTrue.doIfElse(constant(5), constant(6L)) },
            typeOf("an int beside the variable of a long") { p -> p[0].isTrue.doIfElse(constant(5), p[2]) },
            typeOf("an int beside a byte") { p -> p[0].isTrue.doIfElse(constant(5), p[3]) },
            typeOf("an int beside a short") { p -> p[0].isTrue.doIfElse(constant(5), p[4]) },
            typeOf("an int after a long") { p -> p[0].isFalse.doIfElse(p[2], constant(5)) },
            typeOf("a negative int beside a long") { p -> p[0].isTrue.doIfElse(constant(-5), p[2]) },
            typeOf("a boxed int beside a long") { p -> p[0].isTrue.doIfElse(ExpressionDef.Constant(INTEGER, 5), p[2]) },
            typeOf("a sum of ints beside a long") { p -> p[0].isTrue.doIfElse(constant(2).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)), p[2]) },
            typeOf("a conditional of ints beside a long") { p -> p[0].isTrue.doIfElse(p[0].isTrue.doIfElse(constant(5), constant(7)), p[2]) },
            typeOf("an int beside a conditional of longs") { p -> p[0].isTrue.doIfElse(constant(5), p[0].isTrue.doIfElse(constant(6L), p[2])) },
            typeOf("an int beside an Object checked to be a Long") { p ->
                p[0].isFalse.and(p[6].instanceOf(LONG)).doIfElse(p[6], constant(5)) },
            typeOf("the int a switch selects") { p -> switched(TypeDef.OBJECT, constant(5), p[2]) },
            typeOf("the int a case of a switch yields") { p ->
                switched(TypeDef.OBJECT, ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, constant(5).returning()), constant(6L)) },
            typeOf("the int a case yields early") { p ->
                switched(TypeDef.OBJECT, ExpressionDef.SwitchYieldCase(TypeDef.OBJECT,
                    StatementDef.multi(p[0].isTrue.doIf(constant(5).returning()), constant(6L).returning())), constant("a")) },
            typeOf("the int a case yields early beside the long of another") { p ->
                switched(TypeDef.OBJECT, ExpressionDef.SwitchYieldCase(TypeDef.OBJECT,
                    StatementDef.multi(p[0].isTrue.doIf(constant(5).returning()), constant(7).returning())), constant(6L)) },
            typeOf("the int typed Object a case of a Comparable yields early") { p ->
                switched(COMPARABLE, ExpressionDef.SwitchYieldCase(COMPARABLE, StatementDef.multi(
                    p[0].isTrue.doIf(ExpressionDef.Constant(TypeDef.OBJECT, 5).returning()), ExpressionDef.Constant(TypeDef.OBJECT, 7).returning())),
                    ExpressionDef.Constant(TypeDef.OBJECT, 6L)) },
            typeOf("the int typed Object a case of a Comparable yields early beside another") { p ->
                switched(COMPARABLE, ExpressionDef.SwitchYieldCase(COMPARABLE, StatementDef.multi(
                    p[0].isTrue.doIf(ExpressionDef.Constant(TypeDef.OBJECT, 5).returning()), constant(7).returning())), constant(6L)) },
            typeOf("the int a case of a Comparable yields early beside one typed Object") { p ->
                switched(COMPARABLE, ExpressionDef.SwitchYieldCase(COMPARABLE, StatementDef.multi(
                    p[0].isTrue.doIf(constant(5).returning()), ExpressionDef.Constant(TypeDef.OBJECT, 7L).returning())), constant(6L)) },
            ResultCase("the int a case of a Comparable yields early beside one typed Object, returned", COMPARABLE, 5) { p ->
                switched(COMPARABLE, ExpressionDef.SwitchYieldCase(COMPARABLE, StatementDef.multi(
                    p[0].isTrue.doIf(constant(5).returning()), ExpressionDef.Constant(TypeDef.OBJECT, 7).returning())),
                    ExpressionDef.Constant(TypeDef.OBJECT, 6L)) },
            ResultCase("the int a case of a nullable Comparable yields early beside one typed Object, returned", COMPARABLE.makeNullable(), 5) { p ->
                switched(COMPARABLE.makeNullable(), ExpressionDef.SwitchYieldCase(COMPARABLE.makeNullable(), StatementDef.multi(
                    p[0].isTrue.doIf(constant(5).returning()), ExpressionDef.Constant(TypeDef.OBJECT, 7).returning())),
                    ExpressionDef.Constant(TypeDef.OBJECT, 6L)) },
            ResultCase("the hash code of a negative int beside a long", TypeDef.Primitive.INT, -5) { p ->
                p[0].isTrue.doIfElse(constant(-5), p[2]).invokeHashCode() },
            ResultCase("an int beside a long is an Integer", TypeDef.Primitive.BOOLEAN, true) { p ->
                p[0].isTrue.doIfElse(constant(5), p[2]).instanceOf(ClassTypeDef.of(Int::class.javaObjectType)) }
        )

        @JvmStatic
        fun numberReceivers() = listOf(
            ResultCase("the int value of an int beside a number", TypeDef.Primitive.INT, 8) { p ->
                ExpressionDef.IfElse(p[0].isTrue, p[1], p[5], NUMBER).invoke("intValue", TypeDef.Primitive.INT) },
            ResultCase("the int value of an int a switch selects", TypeDef.Primitive.INT, 8) { p ->
                switched(NUMBER, p[1], p[5]).invoke("intValue", TypeDef.Primitive.INT) },
            ResultCase("the int value of a double a switch selects", TypeDef.Primitive.INT, 2) { p ->
                switched(NUMBER, p[5], p[1]).invoke("intValue", TypeDef.Primitive.INT) },
            ResultCase("the int value of an int beside a double", TypeDef.Primitive.INT, 5) { p ->
                switched(NUMBER, constant(5), constant(2.5)).invoke("intValue", TypeDef.Primitive.INT) },
            ResultCase("the int value of ints converted to the long of the switch", TypeDef.Primitive.INT, 5) { _ ->
                switched(LONG, constant(5), constant(6)).invoke("intValue", TypeDef.Primitive.INT) },
            ResultCase("the int value of ints converted to the long of the case that yields them", TypeDef.Primitive.INT, 5) { _ ->
                switched(LONG, ExpressionDef.SwitchYieldCase(LONG, constant(5).returning()),
                    ExpressionDef.SwitchYieldCase(LONG, constant(6).returning())).invoke("intValue", TypeDef.Primitive.INT) }
        )

        @JvmStatic
        fun receiversOrNull(): List<ResultCase> {
            val text = { p: List<VariableDef> -> p[0].isTrue.doIfElse(constant("abc"), nullValue()) }
            return listOf(
                ResultCase("the class", TypeDef.OBJECT, String::class.java) { p -> text(p).invokeGetClass() },
                ResultCase("the class of an int", TypeDef.OBJECT, Int::class.javaObjectType) { p ->
                    p[0].isTrue.doIfElse(p[1].cast(INTEGER), nullValue()).invokeGetClass() },
                ResultCase("a method", TypeDef.Primitive.INT, 3) { p -> text(p).invoke("length", TypeDef.Primitive.INT) },
                ResultCase("a method of a nested conditional", TypeDef.Primitive.INT, 3) { p ->
                    p[0].isTrue.doIfElse(text(p), text(p)).invoke("length", TypeDef.Primitive.INT) },
                ResultCase("a method of a nested conditional cast to its own type", TypeDef.Primitive.INT, 3) { p ->
                    // Such a cast is not written
                    val nested = ExpressionDef.IfElse(p[0].isTrue, constant("abc"), nullValue(), TypeDef.STRING).cast(TypeDef.STRING)
                    ExpressionDef.IfElse(ExpressionDef.trueValue().isTrue, nested, constant("a"), TypeDef.STRING)
                        .invoke("length", TypeDef.Primitive.INT) },
                ResultCase("a method of a switch", TypeDef.Primitive.INT, 3) { p ->
                    p[0].isTrue.doIfElse(ONE, constant(2)).asExpressionSwitch(TypeDef.STRING, mapOf(ONE to constant("abc")), nullValue())
                        .invoke("length", TypeDef.Primitive.INT) },
                ResultCase("an element", TypeDef.OBJECT, "abc") { p ->
                    p[0].isTrue.doIfElse(ONE, constant(2)).asExpressionSwitch(TypeDef.STRING.array(),
                        mapOf(ONE to TypeDef.STRING.array().instantiate(constant("abc"))), nullValue()).arrayElement(0) }
            )
        }
    }
}
