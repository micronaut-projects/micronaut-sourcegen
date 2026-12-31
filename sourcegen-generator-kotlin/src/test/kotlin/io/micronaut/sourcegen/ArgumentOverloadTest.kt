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
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import javax.lang.model.element.Modifier

/**
 * Arguments Kotlin knows more of than the model does: a conditional that is null or of one box, and a field that was
 * checked, which select another overload than the one the model calls, and an integer literal beside a long, which becomes
 * one. Every program is compiled and run.
 */
class ArgumentOverloadTest {

    /** The model calls the method that takes an `Object`, whatever it is given. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("argumentsOfAnObject")
    fun argumentOfAnObjectSelectsNoOverloadOfItsType(argument: Argument) {
        val held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build()
        val type = ClassTypeDef.of("test.${argument.name}")
        val definition = ClassDef.builder(type.name).addModifiers(Modifier.PUBLIC).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("held", TypeDef.OBJECT)
                .build { self, parameters -> self.field(held).assign(parameters[0]) })
        for (parameter in listOf(TypeDef.OBJECT.makeNullable(), INTEGER.makeNullable(), LONG.makeNullable(), TypeDef.Primitive.LONG)) {
            definition.addMethod(MethodDef.builder("pick").addModifiers(Modifier.PUBLIC).addParameter("value", parameter)
                .returns(TypeDef.STRING).build { _, _ -> constant(parameter.toString()).returning() })
        }
        definition.addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
            .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("other", type).returns(TypeDef.STRING)
            .build { self, (flag, other) ->
                argument.body(Values(flag, self.field(held), other.field(held))) { value ->
                    self.invoke("pick", listOf(TypeDef.OBJECT), TypeDef.STRING, listOf(value)).returning()
                }
            })
        compile(definition.build()).use { loader ->
            val cls = loader.loadClass(type.name)
            val instance = cls.getConstructor(Any::class.java).newInstance(6L)
            for (flag in listOf(true, false)) {
                assertEquals(TypeDef.OBJECT.makeNullable().toString(),
                    cls.getMethod("run", Boolean::class.java, cls).invoke(instance, flag, instance), "$flag")
            }
        }
    }

    /** An integer is an `Integer`, also where Kotlin infers one type of it and of a number of another type. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("integersBesideAnotherNumber")
    fun integerBesideANumberOfAnotherTypeStaysAnInteger(elements: Elements) {
        val list = TypeDef.of(List::class.java)
        for ((name, parameters) in listOf("Of" to elements.values, "Swapped" to { value -> elements.values(value).reversed() })) {
            val result = runMethod("test.${elements.name}$name", TypeDef.OBJECT, listOf(TypeDef.OBJECT), 6L) { _, (value) ->
                ClassTypeDef.of(List::class.java).invokeStatic("of", listOf(TypeDef.OBJECT, TypeDef.OBJECT), list, parameters(value)).returning()
            } as List<*>
            assertEquals(setOf(Int::class.javaObjectType, elements.other), result.mapNotNull { it?.javaClass }.toSet())
        }
    }

    /** The values an argument is made of: a flag, and a field of `this` and of a parameter, which hold a `Long`. */
    class Values(val flag: ExpressionDef, val own: VariableDef, val held: VariableDef)

    /** @param body What the method does with the call of an argument */
    class Argument(val name: String, val body: (Values, (ExpressionDef) -> StatementDef) -> StatementDef) {
        override fun toString(): String = name
    }

    /**
     * @param other  The type of the value beside the integer
     * @param values Two values of the method's parameter, which is a `Long`
     */
    class Elements(val name: String, val other: Class<*>, val values: (ExpressionDef) -> List<ExpressionDef>) {
        override fun toString(): String = name
    }

    companion object {
        private val INTEGER = ClassTypeDef.of(Int::class.javaObjectType)
        private val LONG_CLASS = Long::class.javaObjectType
        private val LONG = ClassTypeDef.of(LONG_CLASS)
        private val FIVE = constant(5)
        private val SIX = constant(6L)

        private fun either(flag: ExpressionDef, first: ExpressionDef, second: ExpressionDef, type: TypeDef = TypeDef.OBJECT) =
            ExpressionDef.IfElse(flag.isTrue, first, second, type)

        /** An argument that is given alone. */
        private fun argument(name: String, value: (Values) -> ExpressionDef) = Argument(name) { values, call -> call(value(values)) }

        /** An argument that is given where the field of the parameter was checked to be a `Long`. */
        private fun checked(name: String, value: (Values) -> ExpressionDef) = Argument(name) { values, call ->
            StatementDef.multi(values.held.instanceOf(LONG).isFalse.doIf(constant("other").returning()), call(value(values)))
        }

        @JvmStatic
        fun argumentsOfAnObject() = listOf(
            argument("IntegerOrNull") { either(it.flag, FIVE, nullValue()) },
            argument("NullOrInteger") { either(it.flag, nullValue(), FIVE) },
            argument("LongOrNull") { either(it.flag, SIX, nullValue()) },
            argument("IntegerOrNullTypedNumber") { either(it.flag, FIVE, nullValue(), TypeDef.of(Number::class.java)) },
            argument("IntegerOrNullCastToObject") { it.flag.isTrue.doIfElse(FIVE, nullValue()).cast(TypeDef.OBJECT) },
            argument("SwitchOfIntegerOrNull") {
                it.flag.asExpressionSwitch(TypeDef.OBJECT, mapOf(ExpressionDef.trueValue() to FIVE), nullValue()) },
            argument("CaseThatYieldsNullOrInteger") {
                val case = ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(
                    it.flag.isTrue.doIf(nullValue().returning()), FIVE.returning()))
                constant(1).asExpressionSwitch(TypeDef.OBJECT, mapOf(constant(1) to case), FIVE) },
            argument("FieldItChecksOrNull") { either(it.held.instanceOf(LONG), it.held, nullValue()) },
            checked("CheckedField") { it.held },
            checked("CheckedFieldCastToObject") { it.held.cast(TypeDef.OBJECT) },
            checked("CheckedFieldOrNull") { either(it.flag, it.held, nullValue()) },
            checked("CheckedFieldTwice") { either(it.flag, it.held, it.held) },
            Argument("CastFieldOfThis") { values, call -> values.own.cast(LONG).newLocal("before") { call(values.own) } }
        )

        @JvmStatic
        fun integersBesideAnotherNumber() = listOf(
            Elements("Long", LONG_CLASS) { listOf(FIVE, SIX) },
            Elements("Byte", Byte::class.javaObjectType) { listOf(FIVE, ExpressionDef.primitiveConstant(6.toByte())) },
            Elements("CastLong", LONG_CLASS) { listOf(FIVE, it.cast(LONG)) },
            Elements("ConditionalOfLongs", LONG_CLASS) { listOf(FIVE, either(ExpressionDef.trueValue(), SIX, SIX)) },
            Elements("ConstantTypedObject", LONG_CLASS) { listOf(ExpressionDef.Constant(TypeDef.OBJECT, 5), SIX) },
            Elements("Sum", LONG_CLASS) {
                listOf(FIVE.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)), SIX) }
        )
    }
}
