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
import io.micronaut.sourcegen.KotlinCompileAssertions.render
import io.micronaut.sourcegen.model.AnnotationDef
import io.micronaut.sourcegen.model.AnnotationObjectDef
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.FieldDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import org.jspecify.annotations.NonNull
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import javax.lang.model.element.Modifier

/**
 * The static final fields that are constants of the compiler, `const val`, which other Kotlin code names in an
 * annotation. Every source is compiled with such a consumer, and the value the annotation has is compared.
 */
class ConstantFieldWriteTest {

    @ParameterizedTest(name = "{0}")
    @MethodSource("constantFields")
    fun constantFieldIsAnAnnotationValue(constant: ConstantField) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(constant.type, constant.initializer)).build()
        assertEquals(constant.expected, annotationValue(definition, constant.kotlinType))
    }

    @Test
    fun constantFieldsOfAnEnumAndAnAnnotationTypeAreAnnotationValues() {
        val field = constantField(TypeDef.STRING, ExpressionDef.constant("first\nsecond"))
        for (definition in listOf(
            EnumDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addEnumConstant("FIRST").addField(field).build(),
            AnnotationObjectDef.builder("test.Constants").addModifiers(Modifier.PUBLIC).addField(field).build()
        )) {
            assertEquals("first\nsecond", annotationValue(definition, "String"))
        }
    }

    /** A constant is a public static field of the class without `@JvmField`, which Kotlin rejects on one. */
    @Test
    fun constantFieldIsWrittenWithoutJvmField() {
        val definition = annotatedConstant(JvmField::class.java)
        assertEquals("text", annotationValue(definition, "String"))
        compileAndLoad(render(definition)).use { loader ->
            val written = loader.loadClass("test.Constants").getField("VALUE")
            assertEquals("text", written.get(null))
            assertEquals(1, written.annotations.count { it is java.lang.Deprecated })
        }
    }

    /** `@JvmStatic` asks for a static getter, which Kotlin gives an ordinary property only. */
    @Test
    fun fieldWithJvmStaticKeepsItsGetter() {
        val definition = annotatedConstant(JvmStatic::class.java)
        compileAndLoad(render(definition)).use { loader ->
            assertEquals("text", loader.loadClass("test.Constants").getMethod("getVALUE").invoke(null))
        }
    }

    /** Kotlin has no constant of a nullable type or of a wrapper, and none of a value that is computed. */
    @ParameterizedTest(name = "{0}")
    @MethodSource("otherFields")
    fun otherFieldIsAnOrdinaryProperty(constant: ConstantField) {
        val definition = ClassDef.builder("test.Constants").addModifiers(Modifier.PUBLIC)
            .addField(constantField(constant.type, constant.initializer)).build()
        val source = render(definition)
        assertFalse(source.contains("const val"), source)
        compileAndLoad(source, """
            package test
            class Consumer {
                fun read(): Any? = Constants.VALUE
            }
        """.trimIndent()).use { loader ->
            val consumer = loader.loadClass("test.Consumer")
            assertEquals(constant.expected, consumer.getMethod("read").invoke(consumer.getConstructor().newInstance()))
        }
    }

    /**
     * A field and the value it has.
     *
     * @property description What the field is
     * @property type        The type of the field
     * @property initializer What it is initialized with
     * @property expected    The value of the field
     */
    data class ConstantField(
        val description: String,
        val type: TypeDef,
        val initializer: ExpressionDef,
        val expected: Any
    ) {
        /** The type as a member of a Kotlin annotation has it. */
        val kotlinType: String
            get() = (type as? TypeDef.Primitive)?.name()?.replaceFirstChar { it.uppercaseChar() } ?: "String"

        override fun toString() = description
    }

    companion object {
        private fun constantField(type: TypeDef, initializer: ExpressionDef): FieldDef = FieldDef.builder("VALUE", type)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(initializer)
            .build()

        /** Compiles the constants with a class annotated with the field, and returns the value of the annotation. */
        private fun annotationValue(constants: ObjectDef, kotlinType: String): Any? {
            val consumer = """
                package test
                annotation class Value(val value: $kotlinType)
                @Value(Constants.VALUE)
                class Consumer
            """.trimIndent()
            return compileAndLoad(render(constants), consumer).use { loader ->
                val annotation = loader.loadClass("test.Consumer").annotations.first { it.annotationClass.java.name == "test.Value" }
                annotation.annotationClass.java.getMethod("value").invoke(annotation)
            }
        }

        private fun annotatedConstant(annotation: Class<out Annotation>): ClassDef = ClassDef.builder("test.Constants")
            .addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder("VALUE", TypeDef.STRING)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
                .addAnnotation(ClassTypeDef.of(annotation))
                .addAnnotation(java.lang.Deprecated::class.java)
                .initializer(ExpressionDef.constant("text"))
                .build())
            .build()

        @JvmStatic
        fun constantFields(): List<ConstantField> = listOf(
            ConstantField("a String", TypeDef.STRING, ExpressionDef.constant("text"), "text"),
            ConstantField("a String of several lines", TypeDef.STRING,
                ExpressionDef.constant("a\n|\"\"\"b\"\r\n\\c\t\u0000 \$d \${e}"), "a\n|\"\"\"b\"\r\n\\c\t\u0000 \$d \${e}"),
            ConstantField("a String that ends with line breaks", TypeDef.STRING, ExpressionDef.constant("text\n\n"), "text\n\n"),
            ConstantField("a long String, which is wrapped after the equals sign", TypeDef.STRING,
                ExpressionDef.constant("some words ".repeat(20) + "\nend"), "some words ".repeat(20) + "\nend"),
            ConstantField("an annotated String",
                TypeDef.STRING.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull::class.java)).build()),
                ExpressionDef.constant("text"), "text"),
            ConstantField("a boolean", TypeDef.Primitive.BOOLEAN, ExpressionDef.trueValue(), true),
            ConstantField("a byte", TypeDef.Primitive.BYTE, TypeDef.Primitive.BYTE.constant((-5).toByte()), (-5).toByte()),
            ConstantField("a short", TypeDef.Primitive.SHORT, TypeDef.Primitive.SHORT.constant((-500).toShort()), (-500).toShort()),
            ConstantField("a char", TypeDef.Primitive.CHAR, ExpressionDef.constant('\n'), '\n'),
            ConstantField("an int", TypeDef.Primitive.INT, ExpressionDef.constant(Int.MIN_VALUE), Int.MIN_VALUE),
            ConstantField("a long", TypeDef.Primitive.LONG, ExpressionDef.constant(Long.MIN_VALUE), Long.MIN_VALUE),
            ConstantField("a float", TypeDef.Primitive.FLOAT, ExpressionDef.constant(Float.NaN), Float.NaN),
            ConstantField("a double", TypeDef.Primitive.DOUBLE, ExpressionDef.constant(-0.0), -0.0),
            ConstantField("an int widened to a long", TypeDef.Primitive.LONG, ExpressionDef.constant(-5), -5L),
            // ExpressionDef.constant(Object) types a value as its wrapper
            ConstantField("an Integer", TypeDef.Primitive.INT, ExpressionDef.constant(5 as Any), 5),
            ConstantField("an Integer widened to a long", TypeDef.Primitive.LONG, ExpressionDef.constant(5 as Any), 5L),
            ConstantField("a Byte", TypeDef.Primitive.BYTE, ExpressionDef.constant((-5).toByte() as Any), (-5).toByte()),
            ConstantField("a Character", TypeDef.Primitive.CHAR, ExpressionDef.constant('x' as Any), 'x'),
            ConstantField("a Boolean", TypeDef.Primitive.BOOLEAN, ExpressionDef.constant(true as Any), true)
        )

        @JvmStatic
        fun otherFields(): List<ConstantField> = listOf(
            ConstantField("a nullable String", TypeDef.STRING.makeNullable(), ExpressionDef.constant("text"), "text"),
            ConstantField("a wrapper", ClassTypeDef.of(Integer::class.java), ExpressionDef.constant(5), 5),
            ConstantField("an Object", TypeDef.OBJECT, ExpressionDef.constant("text\n"), "text\n"),
            ConstantField("a computed String", TypeDef.STRING, ClassTypeDef.of(String::class.java)
                .invokeStatic("valueOf", TypeDef.STRING, ExpressionDef.constant(5)), "5")
        )
    }
}
