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
import io.micronaut.sourcegen.model.ExpressionDef.nullValue
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource

/**
 * The structural equality of references Kotlin knows more of than the model does, by a check, a cast or the results of a
 * conditional. The model compares them as `Objects.equals` does. Every program is compiled and run.
 */
class BoxedEqualityTest {

    /** Kotlin compares two values it knows as a `Double` as numbers, where a NaN equals no other and 0.0 equals -0.0. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("comparisonsOfDoubles")
    fun valuesCheckedToBeDoublesAreComparedAsBoxes(comparison: Comparison) {
        assertEquals(true, comparison.run(Double.NaN, Double.NaN))
        assertEquals(true, comparison.run(1.5, 1.5))
        assertEquals(false, comparison.run(0.0, -0.0))
        assertEquals(false, comparison.run(1.5, 2.5))
    }

    /** An integer constant is an `Integer`, which equals no `Long`, whatever Kotlin knows the other value as. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("comparisonsWithAnInteger")
    fun integerConstantEqualsNoValueOfAnotherType(comparison: Comparison) {
        assertEquals(false, comparison.run(comparison.argument, comparison.argument))
    }

    /**
     * @param argument A value of the type the body checks
     * @param body     What the method of two `Object` parameters does
     */
    class Comparison(private val name: String, val argument: Any = 5L, private val body: (List<VariableDef>) -> StatementDef) {

        fun run(first: Any, second: Any): Any? =
            runMethod("test.$name", TypeDef.Primitive.BOOLEAN, listOf(TypeDef.OBJECT, TypeDef.OBJECT), first, second) { _, parameters ->
                body(parameters)
            }

        override fun toString(): String = name
    }

    companion object {
        private val DOUBLE = ClassTypeDef.of(Double::class.javaObjectType)
        private val LONG = ClassTypeDef.of(Long::class.javaObjectType)
        private val FIVE = ExpressionDef.Constant(TypeDef.of(Int::class.javaObjectType), 5)

        /** A conditional of two values, which the model types as an `Object`. */
        private fun either(first: ExpressionDef, second: ExpressionDef) =
            ExpressionDef.IfElse(ExpressionDef.trueValue().isTrue, first, second, TypeDef.OBJECT)

        @JvmStatic
        fun comparisonsOfDoubles() = listOf(
            Comparison("BothChecked") { (first, second) ->
                first.instanceOf(DOUBLE).and(second.instanceOf(DOUBLE).and(first.equalsStructurally(second).isTrue)).returning() },
            Comparison("BothCheckedNotDifferent") { (first, second) ->
                first.instanceOf(DOUBLE).and(second.instanceOf(DOUBLE).and(first.notEqualsStructurally(second).isFalse)).returning() },
            Comparison("BothCheckedByStatements") { (first, second) ->
                StatementDef.multi(
                    first.instanceOf(DOUBLE).isFalse.doIf(ExpressionDef.falseValue().returning()),
                    second.instanceOf(DOUBLE).isFalse.doIf(ExpressionDef.falseValue().returning()),
                    first.equalsStructurally(second).returning()) },
            Comparison("BothCast") { (first, second) ->
                first.cast(DOUBLE).newLocal("a") { second.cast(DOUBLE).newLocal("b") { first.equalsStructurally(second).returning() } } },
            Comparison("ConditionalOfBothChecked") { (first, second) ->
                first.instanceOf(DOUBLE).and(second.instanceOf(DOUBLE)
                    .and(either(first, second).equalsStructurally(either(second, first)).isTrue)).returning() },
            Comparison("ConditionalsOfADoubleOrNull") { (first, second) ->
                either(first.cast(DOUBLE), nullValue()).equalsStructurally(either(second.cast(DOUBLE), nullValue())).returning() }
        )

        @JvmStatic
        fun comparisonsWithAnInteger() = listOf(
            Comparison("CheckedLong") { (value) -> value.instanceOf(LONG).and(value.equalsStructurally(FIVE).isTrue).returning() },
            Comparison("ConstantWithCheckedLong") { (value) -> value.instanceOf(LONG).and(FIVE.equalsStructurally(value).isTrue).returning() },
            Comparison("CheckedLongNotDifferent") { (value) -> value.instanceOf(LONG).and(value.notEqualsStructurally(FIVE).isFalse).returning() },
            Comparison("CheckedByte", 5.toByte()) { (value) ->
                value.instanceOf(ClassTypeDef.of(Byte::class.javaObjectType)).and(value.equalsStructurally(FIVE).isTrue).returning() },
            Comparison("LongCastBefore") { (value) -> value.cast(LONG).newLocal("a") { value.equalsStructurally(FIVE).returning() } },
            Comparison("CastLong") { (value) -> value.cast(LONG).equalsStructurally(FIVE).returning() },
            Comparison("CastString", "a") { (value) -> value.cast(TypeDef.STRING).equalsStructurally(FIVE).returning() },
            Comparison("CastStringWithCastLong", "a") { (value) ->
                value.cast(TypeDef.STRING).equalsStructurally(constant(5L).cast(LONG)).returning() },
            Comparison("ConditionalOfCheckedLong") { (value) ->
                value.instanceOf(LONG).and(either(value, value).equalsStructurally(FIVE).isTrue).returning() },
            Comparison("ConditionalThatChecksForALong") { (value) ->
                ExpressionDef.IfElse(value.instanceOf(LONG), value, nullValue(), TypeDef.OBJECT).equalsStructurally(FIVE).returning() },
            Comparison("CaseThatChecksForALong") { (value) ->
                val case = ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(
                    value.instanceOf(LONG).isFalse.doIf(nullValue().returning()), value.returning()))
                constant(1).asExpressionSwitch(TypeDef.OBJECT, mapOf(constant(1) to case), nullValue()).equalsStructurally(FIVE).returning() },
            Comparison("ConditionalOfLongs") { _ ->
                either(ExpressionDef.Constant(LONG, 5L), ExpressionDef.Constant(LONG, 6L)).equalsStructurally(FIVE).returning() }
        )
    }
}
