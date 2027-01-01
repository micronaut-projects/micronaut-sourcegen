/*
 * Copyright 2017-2027 original authors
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
import io.micronaut.sourcegen.KotlinCompileAssertions.writeBody
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType.GREATER_THAN
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType.LESS_THAN
import io.micronaut.sourcegen.model.ExpressionDef.ConditionExpressionDef
import io.micronaut.sourcegen.model.ExpressionDef.MathBinaryOperation.OpType.ADDITION
import io.micronaut.sourcegen.model.ExpressionDef.MathBinaryOperation.OpType.MULTIPLICATION
import io.micronaut.sourcegen.model.ExpressionDef.MathUnaryOperation.OpType.NEGATE
import io.micronaut.sourcegen.model.ExpressionDef.constant
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.VariableDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.io.Serializable
import javax.lang.model.element.Modifier

/**
 * A `<` that is followed by a `>` is a comparison, not the start of type arguments, whatever its second operand is and
 * wherever the two are written. Every program is compiled and run.
 */
class LessThanTest {

    /** Every second operand, in every place where a `>` follows it. */
    @Test
    fun lessThanIsNotReadAsTypeArguments() {
        val builder = ClassDef.builder("test.Less").addModifiers(Modifier.PUBLIC)
        for ((i, operand) in OPERANDS.withIndex()) for ((j, place) in PLACES.withIndex()) {
            builder.addMethod(MethodDef.builder("run${i}_$j").addModifiers(Modifier.PUBLIC).returns(BOOLEAN)
                .addParameter("a", INT).addParameter("b", INT).addParameter("d", TypeDef.Primitive.DOUBLE).addParameter("e", BOOLEAN)
                .build { _, p -> place.first(p, p[0].compare(LESS_THAN, operand.first(p))).returning() })
        }
        val definition = builder.build()
        compile(definition).use { loader ->
            val instance = newInstance(loader, definition)
            for ((i, operand) in OPERANDS.withIndex()) for ((j, place) in PLACES.withIndex()) for (v in VALUES) {
                val method = instance.javaClass.getMethod("run${i}_$j", Int::class.java, Int::class.java, Double::class.java, Boolean::class.java)
                assertEquals(place.second(v, v.a < operand.second(v)), method.invoke(instance, v.a, v.b, v.d, v.e), "operand $i, place $j, $v")
            }
        }
    }

    /** The constants of an enum take the same arguments. */
    @Test
    fun lessThanInTheArgumentsOfAnEnumConstant() {
        val (min, max) = listOf("MIN_VALUE", "MAX_VALUE").map { ClassTypeDef.of(Integer::class.java).getStaticField(it, INT) }
        val definition = EnumDef.builder("test.Limits").addModifiers(Modifier.PUBLIC)
            .addEnumConstant("LIMIT", min.compare(LESS_THAN, max), min.compare(GREATER_THAN, max))
            .addField(FieldDef.builder("less", BOOLEAN).addModifiers(Modifier.PUBLIC).build())
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PRIVATE).addParameter("less", BOOLEAN).addParameter("greater", BOOLEAN)
                .build { self, p -> self.field("less", BOOLEAN).put(p[0]) })
            .build()
        compile(definition).use { loader ->
            val constant = loader.loadClass("test.Limits").enumConstants.single()
            assertEquals(true, constant.javaClass.getDeclaredField("less").apply { isAccessible = true }.get(constant))
        }
    }

    /** The second operand is read in the scope of the method, which can have a parameter of any name. */
    @Test
    fun secondOperandKeepsItsScope() {
        val limit = FieldDef.builder("limit", INT).addModifiers(Modifier.PUBLIC).initializer(constant(3)).build()
        val definition = ClassDef.builder("test.Scoped").addModifiers(Modifier.PUBLIC).addField(limit)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(BOOLEAN).addParameter("a", INT).addParameter("kotlin", INT)
                .build { self, p -> p[0].compare(LESS_THAN, self.field(limit).math(ADDITION, p[1]).math(MULTIPLICATION, constant(2))).returning() })
            .build()
        assertEquals(listOf(true, false), runEach(definition, listOf(7, 8), 1))
    }

    /** A name can have any letter, and is written without backticks where Kotlin takes it. */
    @ParameterizedTest
    @ValueSource(strings = ["b", "b_1", "\u03b2", "\u540d\u524d", "b\u0663", "two words", "in", "\u00e9t\u00e9"])
    fun secondOperandIsAName(name: String) {
        val definition = ClassDef.builder("test.Named").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(BOOLEAN).addParameter("a", INT).addParameter(name, INT)
                .build { _, p -> differ(p[0].compare(LESS_THAN, p[1]), p[0].compare(GREATER_THAN, constant(3))).returning() })
            .build()
        assertEquals(listOf(true, false, true), runEach(definition, listOf(1, 3, 5), 2))
    }

    /** An argument cast to several bounds is a block of several lines, which is indented as a part of the statement. */
    @Test
    fun secondOperandHasABlock() {
        val t = TypeDef.variable("T", TypeDef.of(CharSequence::class.java), TypeDef.of(Serializable::class.java))
        val length = MethodDef.builder("length").addModifiers(Modifier.PUBLIC, Modifier.STATIC).addTypeVariable(t).addParameter("value", t).returns(INT).build()
        val definition = ClassDef.builder("test.Lengths").addModifiers(Modifier.PUBLIC)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(BOOLEAN).addParameter("a", INT).addParameter("value", TypeDef.OBJECT)
                .build { _, p -> ClassTypeDef.of(Lengths::class.java).let { lengths ->
                    val less = p[0].compare(LESS_THAN, lengths.invokeStatic(length, p[1]))
                    lengths.invokeStatic("both", listOf(BOOLEAN, BOOLEAN), BOOLEAN, less, p[0].compare(GREATER_THAN, constant(1))).returning()
                } })
            .build()
        assertEquals(listOf(false, true, false), runEach(definition, listOf(1, 2, 3), "abc"))
    }

    /** Called by the generated classes. */
    object Lengths {

        @JvmStatic
        fun <T> length(value: T): Int where T : CharSequence, T : Serializable = value.length

        @JvmStatic
        fun both(first: Boolean, second: Boolean): Boolean = first && second
    }

    /** A name takes no parentheses, and neither does arithmetic, unless it starts with them. */
    @Test
    fun parenthesesAreWrittenWhereNeeded() {
        val body = { second: (ExpressionDef) -> ExpressionDef -> writeBody(BOOLEAN, INT, INT) { _, p -> p[0].compare(LESS_THAN, second(p[1])).returning() } }
        assertEquals("return `value` < `value`", body { it })
        assertEquals("return `value` < 5", body { constant(5) })
        assertEquals("return `value` < -`value`", body { it.math(NEGATE) })
        assertEquals("return `value` < `value` + 1", body { it.math(ADDITION, constant(1)) })
        assertEquals("return `value` < when { else -> (`value` + 1) * 2 }", body { it.math(ADDITION, constant(1)).math(MULTIPLICATION, constant(2)) })
    }

    private companion object {

        val INT: TypeDef = TypeDef.Primitive.INT
        val BOOLEAN: TypeDef = TypeDef.Primitive.BOOLEAN

        data class Values(val a: Int, val b: Int, val d: Double, val e: Boolean)

        val VALUES = listOf(1, 3, -2).flatMap { a -> listOf(2, -3).flatMap { b -> listOf(1.0, 4.0).flatMap { d -> listOf(Values(a, b, d, true), Values(a, b, d, false)) } } }

        /** What `run` gives for each first argument, of a class that is compiled once. */
        private fun runEach(definition: ClassDef, first: List<Int>, second: Any): List<Any?> = compile(definition).use { loader ->
            val instance = newInstance(loader, definition)
            val run = instance.javaClass.methods.single { it.name == "run" }
            first.map { run.invoke(instance, it, second) }
        }

        /** A call whose result depends on both arguments. */
        private fun differ(first: ExpressionDef, second: ExpressionDef) =
            ClassTypeDef.of(java.lang.Boolean::class.java).invokeStatic("logicalXor", listOf(BOOLEAN, BOOLEAN), BOOLEAN, first, second)

        private fun greater(p: List<VariableDef>) = p[2].compare(GREATER_THAN, constant(3.0))

        /** The second operands, and what they are for the values. */
        val OPERANDS = listOf<Pair<(List<VariableDef>) -> ExpressionDef, (Values) -> Long>>(
            { p: List<VariableDef> -> p[1] } to { v -> v.b.toLong() },
            { p: List<VariableDef> -> p[1].math(NEGATE) } to { v -> -v.b.toLong() },
            { p: List<VariableDef> -> p[1].math(ADDITION, constant(1)) } to { v -> v.b + 1L },
            { p: List<VariableDef> -> p[1].math(ADDITION, constant(1)).math(MULTIPLICATION, constant(2)) } to { v -> (v.b + 1L) * 2 },
            { p: List<VariableDef> -> p[1].math(NEGATE).math(ADDITION, constant(1)) } to { v -> 1L - v.b },
            { p: List<VariableDef> -> p[1].math(NEGATE).cast(TypeDef.Primitive.LONG) } to { v -> -v.b.toLong() },
            { p: List<VariableDef> -> p[1].cast(TypeDef.OBJECT).cast(INT) } to { v -> v.b.toLong() },
            { p: List<VariableDef> -> p[1].invokeHashCode() } to { v -> v.b.toLong() },
            { p: List<VariableDef> -> greater(p).doIfElse(constant(1), constant(2)) } to { v -> if (v.d > 3) 1 else 2 },
            { p: List<VariableDef> -> greater(p).doIfElse(p[1], constant(2)).cast(TypeDef.Primitive.LONG) } to { v -> if (v.d > 3) v.b.toLong() else 2 },
            { p: List<VariableDef> -> greater(p).doIfElse(constant(1), constant(2)).math(ADDITION, p[1]) } to { v -> (if (v.d > 3) 1L else 2L) + v.b }
        )

        /** What is done with a comparison, and the result. */
        val PLACES = listOf<Pair<(List<VariableDef>, ConditionExpressionDef) -> ExpressionDef, (Values, Boolean) -> Boolean>>(
            { _: List<VariableDef>, less: ConditionExpressionDef -> less } to { _, less -> less },
            { p: List<VariableDef>, less: ConditionExpressionDef -> less.and(greater(p)) } to { v, less -> less && v.d > 3 },
            { p: List<VariableDef>, less: ConditionExpressionDef -> less.or(greater(p)) } to { v, less -> less || v.d > 3 },
            { p: List<VariableDef>, less: ConditionExpressionDef -> less.doIfElse(greater(p), p[3]) } to { v, less -> if (less) v.d > 3 else v.e },
            { p: List<VariableDef>, less: ConditionExpressionDef -> differ(less, greater(p)) } to { v, less -> less != v.d > 3 },
            { p: List<VariableDef>, less: ConditionExpressionDef -> differ(p[3].isTrue.and(less), greater(p)) } to { v, less -> (v.e && less) != v.d > 3 },
            { p: List<VariableDef>, less: ConditionExpressionDef -> differ(p[3].isTrue.doIfElse(p[3], less), greater(p)) } to { v, less -> (v.e || less) != v.d > 3 },
            { p: List<VariableDef>, less: ConditionExpressionDef -> BOOLEAN.array().instantiate(less, greater(p)).arrayElement(0) } to { _, less -> less },
            { p: List<VariableDef>, less: ConditionExpressionDef -> TypeDef.OBJECT.array().instantiate(p[3], less, p[1], greater(p)).arrayElement(1).cast(BOOLEAN) } to { _, less -> less }
        )
    }
}
