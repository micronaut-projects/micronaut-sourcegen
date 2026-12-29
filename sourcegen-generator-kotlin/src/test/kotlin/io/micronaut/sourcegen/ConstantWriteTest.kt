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

import io.micronaut.sourcegen.KotlinCompileAssertions.compileAndLoad
import io.micronaut.sourcegen.KotlinCompileAssertions.newInstance
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.KotlinCompileAssertions.runMethod
import io.micronaut.sourcegen.model.AnnotationDef
import io.micronaut.sourcegen.model.AnnotationObjectDef
import io.micronaut.sourcegen.model.AnnotationObjectDef.AnnotationMemberDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.TypeDef
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Named.named
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments.arguments
import org.junit.jupiter.params.provider.MethodSource
import javax.lang.model.element.Modifier

/**
 * Constants of the model written as Kotlin literals: bytes and shorts that box as their own type, `Long.MIN_VALUE`,
 * negative constants as receivers, values of another class than the type, and strings a source file cannot hold. Every
 * program is compiled and run.
 */
class ConstantWriteTest {

    /**
     * A method returning an expression of constants returns what the other backends return. Each case names the
     * literal the source used to write wrongly.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("returnedConstants")
    fun constantIsReturnedAsTheBytecodeReturnsIt(constant: ConstantCase) {
        val result = runMethod("test.${constant.className}", constant.returns, listOf()) { _, _ -> constant.value.returning() }
        assertEquals(constant.expected, result)
    }

    /**
     * A string constant keeps its characters wherever it is written: returned, in an array, as the initializer of a
     * field and in an annotation, as a value, in an array and in a nested annotation. A source file has no encoding for
     * an unpaired surrogate, so compiling it proves that the literal escapes one.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("strings")
    fun stringConstantKeepsItsCharacters(value: String) {
        val constant = ExpressionDef.constant(value)
        val text = AnnotationDef.builder(ClassTypeDef.of("test.Text")).addMember("value", value).build()
        val annotation = AnnotationDef.builder(ClassTypeDef.of("test.Texts")).addMember("value", value)
            .addMember("array", listOf(value, "other")).addMember("nested", text).build()
        val definition = ClassDef.builder("test.StringConstant").addModifiers(Modifier.PUBLIC).addAnnotation(annotation)
            .addField(FieldDef.builder("FIELD", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .initializer(constant).build())
            .addMethod(MethodDef.builder("returned").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build { _, _ -> constant.returning() })
            .addMethod(MethodDef.builder("inAnArray").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING.array())
                .build { _, _ -> ExpressionDef.constant(arrayOf(value)).returning() })
            .build()
        val annotations = """
            package test
            annotation class Text(val value: String)
            annotation class Texts(val value: String, val array: Array<String>, val nested: Text)
            """
        compileAndLoad(render(definition), annotations).use { loader ->
            val cls = loader.loadClass(definition.name)
            val instance = newInstance(loader, definition)
            assertEquals(value, cls.getMethod("returned").invoke(instance))
            assertArrayEquals(arrayOf(value), cls.getMethod("inAnArray").invoke(instance) as Array<*>)
            assertEquals(value, cls.getField("FIELD").get(null))
            val texts = cls.annotations.first { it.annotationClass.java.name == "test.Texts" }
            assertEquals(value, memberOf(texts, "value"))
            assertArrayEquals(arrayOf(value, "other"), memberOf(texts, "array") as Array<*>)
            assertEquals(value, memberOf(memberOf(texts, "nested") as Annotation, "value"))
        }
    }

    /** The default of an annotation member is a constant too: a string, an array of strings and a nested annotation. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("strings")
    fun stringDefaultOfAnAnnotationMemberKeepsItsCharacters(value: String) {
        val text = ClassTypeDef.of("test.Text")
        val definition = AnnotationObjectDef.builder("test.Defaults").addModifiers(Modifier.PUBLIC)
            .addMember(AnnotationMemberDef.builder("value", TypeDef.STRING).withDefault(ExpressionDef.constant(value)).build())
            .addMember(AnnotationMemberDef.builder("array", TypeDef.STRING.array())
                .withDefault(ExpressionDef.constant(arrayOf(value, "other"))).build())
            .addMember(AnnotationMemberDef.builder("nested", text)
                .withDefault(AnnotationDef.builder(text).addMember("value", value).build()).build())
            .build()
        val annotated = "package test\n\nannotation class Text(val value: String)\n\n@Defaults\nclass Annotated"
        compileAndLoad(render(definition), annotated).use { loader ->
            val defaults = loader.loadClass("test.Annotated").annotations.first { it.annotationClass.java.name == definition.name }
            assertEquals(value, memberOf(defaults, "value"))
            assertArrayEquals(arrayOf(value, "other"), memberOf(defaults, "array") as Array<*>)
            assertEquals(value, memberOf(memberOf(defaults, "nested") as Annotation, "value"))
        }
    }

    private fun memberOf(annotation: Annotation, name: String): Any? =
        annotation.annotationClass.java.getMethod(name).invoke(annotation)

    /** A constant expression returned from the method `run` of the class `test.<className>`. */
    data class ConstantCase(
        val description: String,
        val className: String,
        val returns: TypeDef,
        val value: ExpressionDef,
        val expected: Any
    ) {
        override fun toString() = description
    }

    companion object {
        @JvmStatic
        fun returnedConstants() = listOf(
            ConstantCase("a byte constant returned as an Object boxes as a Byte, not an Int",
                "SmallByteConstant", TypeDef.OBJECT, TypeDef.Primitive.BYTE.constant(5.toByte()), 5.toByte()),
            ConstantCase("a short constant returned as an Object boxes as a Short, not an Int",
                "SmallShortConstant", TypeDef.OBJECT, TypeDef.Primitive.SHORT.constant(5.toShort()), 5.toShort()),
            ConstantCase("a byte constant cast to Object boxes as a Byte",
                "ByteConstantBox", TypeDef.OBJECT, ExpressionDef.primitiveConstant(5.toByte()).cast(TypeDef.OBJECT), 5.toByte()),
            // Long.hashCode(-1L) is 0; Kotlin reads -1L.hashCode() as -(1L.hashCode())
            ConstantCase("a negative constant receiver is parenthesized, not read as -(1L.hashCode())",
                "NegativeReceiver", TypeDef.Primitive.INT, ExpressionDef.constant(-1L).invokeHashCode(), 0),
            ConstantCase("Long.MIN_VALUE compiles, although its magnitude is no Long literal",
                "LongMinValue", TypeDef.Primitive.LONG, ExpressionDef.constant(Long.MIN_VALUE), Long.MIN_VALUE),
            ConstantCase("an int constant of a character is its code, not the bare character: return a",
                "IntOfChar", TypeDef.Primitive.INT, TypeDef.Primitive.INT.constant('a'), 97),
            ConstantCase("an Integer constant of a character is its code",
                "IntegerOfChar", TypeDef.OBJECT, ExpressionDef.Constant(TypeDef.Primitive.INT_WRAPPER, 'a'), 97),
            ConstantCase("a long constant of a character is its code, not aL",
                "LongOfChar", TypeDef.Primitive.LONG, TypeDef.Primitive.LONG.constant('a'), 97L),
            ConstantCase("a double constant of a character is its code",
                "DoubleOfChar", TypeDef.Primitive.DOUBLE, TypeDef.Primitive.DOUBLE.constant('a'), 97.0),
            ConstantCase("a byte constant beyond the range of a byte is narrowed, not the Int 300",
                "ByteOfInt", TypeDef.Primitive.BYTE, TypeDef.Primitive.BYTE.constant(300), 44.toByte()),
            ConstantCase("a byte constant beyond the range of a byte is narrowed before it is widened",
                "WidenedByteOfInt", TypeDef.Primitive.INT, TypeDef.Primitive.BYTE.constant(300), 44),
            ConstantCase("a short constant beyond the range of a short is narrowed",
                "ShortOfInt", TypeDef.Primitive.SHORT, TypeDef.Primitive.SHORT.constant(70000), 4464.toShort()),
            ConstantCase("an int constant of a long is narrowed, not the Long 3000000000",
                "IntOfLong", TypeDef.Primitive.INT, TypeDef.Primitive.INT.constant(3000000000L), -1294967296),
            ConstantCase("a long constant of a double is truncated, not 1.5L",
                "LongOfDouble", TypeDef.Primitive.LONG, TypeDef.Primitive.LONG.constant(1.5), 1L),
            ConstantCase("a double constant of a float is the value of the float, not the double of its digits",
                "DoubleOfFloat", TypeDef.Primitive.DOUBLE, TypeDef.Primitive.DOUBLE.constant(0.1f), 0.1f.toDouble()),
            ConstantCase("a constant of an annotated int is a literal of the int",
                "AnnotatedInt", TypeDef.Primitive.INT, ExpressionDef.Constant(annotated(TypeDef.Primitive.INT), 'a'), 97),
            ConstantCase("a constant of an annotated Long is a literal of the Long",
                "AnnotatedLong", TypeDef.OBJECT, ExpressionDef.Constant(annotated(TypeDef.Primitive.LONG_WRAPPER), 'a'), 97L),
            ConstantCase("a constant of an annotated String is quoted",
                "AnnotatedString", TypeDef.STRING, ExpressionDef.Constant(annotated(TypeDef.STRING), "abc"), "abc"),
            ConstantCase("a middle dot is no space, which KotlinPoet writes it as",
                "MiddleDotChar", TypeDef.Primitive.CHAR, ExpressionDef.constant('\u00b7'), '\u00b7'),
            ConstantCase("a white diamond is a character, not the place to wrap a line KotlinPoet takes it for",
                "WhiteDiamondChar", TypeDef.Primitive.CHAR, ExpressionDef.constant('\u2662'), '\u2662')
        )

        private fun annotated(type: TypeDef): TypeDef =
            type.annotated(AnnotationDef.builder(Deprecated::class.java).build()) as TypeDef

        @JvmStatic
        fun strings() = listOf(
            arguments(named("an unpaired high surrogate", "a\ud800b")),
            arguments(named("an unpaired low surrogate", "\udc00")),
            arguments(named("a surrogate pair", "ok \ud83d\ude00")),
            arguments(named("an unpaired surrogate and characters Kotlin escapes", "\$x \${y} \"q\" 's' \\ \t\u0001\ud800")),
            arguments(named("an unpaired surrogate and characters KotlinPoet replaces", "a b\u00b7c\u2662d\ud800")),
            arguments(named("an unpaired surrogate on several lines", "a\n\ud800\n")),
            arguments(named("a carriage return on several lines", "a\r\nb\rc\n")),
            arguments(named("a line break at the end", "a\nb\n")),
            arguments(named("several lines", "a\nb \$x \"q\"")),
            arguments(named("characters KotlinPoet replaces", "a b\u00b7c\u2662d"))
        )
    }
}
