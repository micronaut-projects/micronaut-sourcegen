/*
 * Copyright 2017-2023 original authors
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

import com.squareup.kotlinpoet.*
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import io.micronaut.core.reflect.ClassUtils
import io.micronaut.sourcegen.model.*
import io.micronaut.sourcegen.model.ExpressionDef.*
import io.micronaut.sourcegen.model.ExpressionDef.IfElse
import io.micronaut.sourcegen.model.ExpressionDef.Switch
import io.micronaut.sourcegen.model.StatementDef.*
import java.lang.reflect.Array

/*
 * The literals of the constants of the model.
 */

private val FLOAT = ClassName("kotlin", "Float")

private val DOUBLE = ClassName("kotlin", "Double")

/** The types of `kotlin.collections` whose variables are covariant, but for the key of the map. */
private val READ_ONLY_COLLECTIONS = setOf("Iterable", "Iterator", "ListIterator", "Collection", "List", "Set", "Map", "Entry")

/**
 * The type of the literal a constant is written as. The type of the constant tells it for a primitive, a box, a string,
 * a class, an enum and an array. Any other type is a supertype of the value, and the class of the value tells it, as it
 * does for the bytecode writers: a `Long` typed as an `Object` is a `Long`, whose literal is no `Int`.
 *
 * @param constant The constant
 * @return The type Kotlin gives the literal
 */
internal fun literalTypeOf(constant: Constant): TypeDef {
    val value = constant.value ?: return constant.type
    val type = TypeHierarchy.unwrap(constant.type)
    if (type is TypeDef.Primitive || type is TypeDef.Array || type is ClassTypeDef && (type.isEnum
            || type.name == TypeDef.STRING.name || type.name == TypeDef.CLASS.name || KotlinConversions.unboxed(type) != null)) {
        return constant.type
    }
    return when (value) {
        is TypeDef -> TypeDef.CLASS
        // The enum that declares it: a constant with a body is of an anonymous subclass
        is Enum<*> -> TypeDef.of(value.declaringJavaClass)
        else -> TypeDef.of(value.javaClass)
    }
}

/**
 * Whether a value is a constant typed as a supertype of its value, whose literal is not of the type of the model. A cast
 * to the type it has is not written.
 */
internal fun isSupertypeConstant(value: ExpressionDef): Boolean = when (value) {
    is Constant -> literalTypeOf(value) != value.type
    is Cast -> value.type == value.expressionDef.type() && isSupertypeConstant(value.expressionDef)
    else -> false
}

/** Whether a value is such a constant, or a conditional or a switch one of whose results is, also of a nested one. */
internal fun resultsInSupertypeConstant(value: ExpressionDef): Boolean = anyResult(value, ::isSupertypeConstant)

/**
 * Whether such a value is written to a class or an array that does not take it: a conditional of a `5` typed as a
 * `Number` to an `Integer`. Kotlin types it as the model does, and it is cast to the type written to, as the JVM checks
 * it. A constant alone is typed by its literal.
 *
 * @param target The type written to
 * @param value  The value
 * @return Whether the value is cast to the type
 */
internal fun narrowsSupertypeConstant(target: TypeDef, value: ExpressionDef): Boolean {
    val targetType = TypeHierarchy.unwrap(target)
    if (targetType is TypeDef.Primitive || !resultsInSupertypeConstant(value)) {
        return false
    }
    val constant = unwrapCasts(value) as? Constant
    val valueType = TypeHierarchy.unwrap(if (constant == null) value.type() else literalTypeOf(constant))
    if (constant == null && (targetType is TypeDef.TypeVariable || valueType is TypeDef.TypeVariable)) {
        // A type variable takes no other type, and a value of one can be null in Kotlin, whatever its bound
        return targetType != valueType
    }
    // Kotlin's arrays are invariant, where a `String[][]` is an `Object[]`
    return targetType is TypeDef.Array && valueType != targetType || requiresImplicitReturnCast(target, valueType)
}

/** Whether a value is a constant that is not null, or a conditional or a switch all of whose results are, also of a nested one. */
internal fun resultsInValues(value: ExpressionDef): Boolean =
    !anyResult(value) { result -> (unwrapCasts(result) as? Constant)?.value == null }

/** Whether a value, or one of the results of a conditional or a switch, also of a nested one, matches. */
internal fun anyResult(value: ExpressionDef, matches: (ExpressionDef) -> Boolean): Boolean = when (value) {
    is IfElse -> anyResult(value.ifExpression, matches) || anyResult(value.elseExpression, matches)
    is Switch -> (value.cases.values + listOfNotNull(value.defaultCase)).any { anyResult(it, matches) }
    is SwitchYieldCase -> yieldedBy(value).any { anyResult(it, matches) }
    else -> matches(value)
}

/** The values the returns of a case of a switch expression yield. */
internal fun yieldedBy(yieldCase: SwitchYieldCase): List<ExpressionDef> =
    buildList { ownReturns(yieldCase.statement) { returned -> returned.expression?.let { add(it) } } }

internal fun KotlinWriteContext.renderConstantExpression(
    constant: Constant,
    methodDef: MethodDef,
    scope: KotlinRenderScope
): CodeBlock {
    val type = TypeHierarchy.unwrap(literalTypeOf(constant))
    val value = constant.value ?: return CodeBlock.of("null")
    if (type is ClassTypeDef && type.isEnum) {
        return renderExpressionCode(
            null, methodDef, scope, VariableDef.StaticField(
                type,
                if (value is Enum<*>) value.name else value.toString(),
                type
            )
        )
    }
    if (type is TypeDef.Primitive) {
        return renderPrimitiveConstant(type.name(), value)
    } else if (type is TypeDef.Array) {
        if (value.javaClass.isArray) {
            return renderArrayConstant(type, value, methodDef, scope)
        }
    } else if (type is ClassTypeDef) {
        return renderClassConstant(type, value, scope)
    }
    throw IllegalStateException("Unrecognized expression: $constant")
}

/** A constant of a class type: a class literal, a box or a string. */
private fun KotlinWriteContext.renderClassConstant(type: ClassTypeDef, value: Any, scope: KotlinRenderScope): CodeBlock {
    val literal = if (value is Class<*>) TypeDef.of(value) else value as? TypeDef
    if (literal != null) {
        return renderClassLiteral(literal)
    }
    val name = type.name
    return if (ClassUtils.isJavaLangType(name)) {
        when (name) {
            "java.lang.Byte" -> renderPrimitiveConstant("byte", value)
            "java.lang.Short" -> renderPrimitiveConstant("short", value)
            "java.lang.Character" -> renderPrimitiveConstant("char", value)
            "java.lang.Integer" -> renderPrimitiveConstant("int", value)
            "java.lang.Long" -> renderPrimitiveConstant("long", value)
            "java.lang.Float" -> renderPrimitiveConstant("float", value)
            "java.lang.Double" -> renderPrimitiveConstant("double", value)
            "java.lang.String" -> if (scope.annotationDefault) asAnnotationStringLiteral(value.toString())
                else asStringLiteral(value.toString())
            else -> CodeBlock.of("%L", value)
        }
    } else {
        CodeBlock.of("%L", value)
    }
}

/** A class literal, which names the class without type arguments. */
private fun KotlinWriteContext.renderClassLiteral(literal: TypeDef): CodeBlock {
    val literalType = TypeHierarchy.unwrap(literal).let { (it as? ClassTypeDef.Parameterized)?.rawType ?: it }
    if (literalType == TypeDef.VOID) {
        // Kotlin has no literal for void: the class of its Unit is another
        return CodeBlock.of("%T.TYPE", ClassName("java.lang", "Void"))
    }
    val componentType = (literalType as? TypeDef.Array)?.let { asType(it.componentType, null) }
    if (componentType is ParameterizedTypeName) {
        // Kotlin has no literal for an array of a generic class, whose class is the one of any type argument
        val arguments = (TypeHierarchy.unwrap(literalType.componentType) as? ClassTypeDef.Parameterized)?.typeArguments.orEmpty()
        val component: TypeName = componentType.copy(typeArguments = componentType.typeArguments.mapIndexed { index, name ->
            if (arguments.getOrNull(index)?.let { namesUnknownVariable(it) } == true || namesSupertypeInCollection(componentType, index)) STAR else name
        })
        val element = (1 until literalType.dimensions).fold(component) { type, _ -> ARRAY.parameterizedBy(type) }
        // Qualified: a member function named arrayOf would be resolved first
        return CodeBlock.of("kotlin.arrayOf<%T>().javaClass", element)
    }
    // The class of an Int is the one of the primitive, unless asked for the one of the box
    return CodeBlock.of(if (KotlinConversions.unboxed(literalType) != null) "%T::class.javaObjectType" else "%T::class.java",
        if (literalType is ClassTypeDef) asClassName(literalType) else asType(literal, null))
}

/**
 * Whether a type argument names a variable that no type can be written for here, which could be out of the bound of the class. A variable with a
 * single bound that names none is written as the bound, which a class with that bound takes.
 */
private fun namesUnknownVariable(argument: TypeDef): Boolean = when (val type = TypeHierarchy.unwrap(argument)) {
    is TypeDef.TypeVariable -> TypeHierarchy.mentionsVariable(type.bounds.singleOrNull() ?: type) { true }
    is TypeDef.Array -> namesUnknownVariable(type.componentType)
    is TypeDef.Wildcard -> (type.upperBounds + type.lowerBounds).any(::namesUnknownVariable)
    is ClassTypeDef.Parameterized -> TypeHierarchy.mentionsVariable(type.rawType) { true } || type.typeArguments.any(::namesUnknownVariable)
    else -> TypeHierarchy.mentionsVariable(type) { true }
}

/**
 * Whether a type argument is or names one of a supertype, as of a `List<? super String>`, where Kotlin has none: its read-only collections are of `out E`, but
 * for the key of a map.
 */
private fun namesSupertypeInCollection(type: ParameterizedTypeName, index: Int): Boolean {
    val argument = type.typeArguments[index]
    val isCovariant = type.rawType.packageName == "kotlin.collections" && type.rawType.simpleName in READ_ONLY_COLLECTIONS && (type.rawType != MAP || index > 0)
    return argument is WildcardTypeName && argument.inTypes.isNotEmpty() && isCovariant
        || ((argument as? WildcardTypeName)?.let { it.inTypes + it.outTypes } ?: listOf(argument))
            .any { named -> named is ParameterizedTypeName && named.typeArguments.indices.any { namesSupertypeInCollection(named, it) } }
}

/**
 * An array of constants. It is one of the class of the value, as the bytecode creates it, cast to the type it is declared
 * as where that is another: arrays are invariant in Kotlin, a `String[]` typed as an `Object[]` is no `Array<Any>`, nor is
 * the `Array<String?>` of one that holds a `null` an `Array<String>`.
 */
private fun KotlinWriteContext.renderArrayConstant(
    type: TypeDef.Array,
    value: Any,
    methodDef: MethodDef,
    scope: KotlinRenderScope
): CodeBlock {
    val builder = CodeBlock.builder()
    val length = Array.getLength(value)
    val ofSubtype = javaClassOf(type)?.let { it != value.javaClass && it.isInstance(value) } == true
    val componentType = TypeHierarchy.unwrap(arrayElementType(if (ofSubtype) TypeDef.of(value.javaClass) as TypeDef.Array else type))
    for (i in 0 until length) {
        val element = Array.get(value, i)
        builder.add(
            if (isByteOrShort(componentType) && element is Number) {
                // The factory takes the literal as the byte or the short it is an element of
                CodeBlock.of("%L", element)
            } else {
                renderConstantExpression(Constant(componentType, element), methodDef, scope)
            }
        )
        if (i + 1 != length) {
            builder.add(", ")
        }
    }
    if (componentType is TypeDef.Primitive) {
        return CodeBlock.of("%L(%L)", arrayOfFunction(componentType), builder.build())
    }
    val holdsNull = (0 until length).any { Array.get(value, it) == null }
    val elementType = asType(if (holdsNull) componentType.makeNullable() else componentType, null)
    val array = CodeBlock.of("arrayOf<%T>(%L)", elementType, builder.build())
    return if (ofSubtype || holdsNull) CodeBlock.of(CAST_FORMAT, array, asType(type, null)) else array
}

private fun renderPrimitiveConstant(name: String, value: Any): CodeBlock {
    val number = value as? Number
    return when (name) {
        // The literal of the smallest value is out of range: it is the negation of a literal one too large
        "long" -> if (number?.toLong() == Long.MIN_VALUE) CodeBlock.of("%T.MIN_VALUE", ClassName("kotlin", "Long"))
            // Kotlin only accepts an upper case long suffix
            else CodeBlock.of("%LL", value)
        "int" -> if (number != null && number.toLong() == Int.MIN_VALUE.toLong()) CodeBlock.of("%T.MIN_VALUE", ClassName("kotlin", "Int"))
            else CodeBlock.of("%L", value)
        // An integer literal is an Int, where no byte or short is expected: boxed, compared or a key
        "byte", "short" -> CodeBlock.of(if (value.toString().startsWith("-")) "(%L).%L()" else "%L.%L()",
            value, if (name == "byte") "toByte" else "toShort")
        "float" -> asFloatingPointLiteral(value, FLOAT)
        "double" -> asFloatingPointLiteral(value, DOUBLE)
        "char" -> CodeBlock.of("'%L'", characterLiteralWithoutSingleQuotes(asChar(value)))
        else -> CodeBlock.of("%L", value)
    }
}

private fun asChar(value: Any): Char {
    return when (value) {
        is Char -> value
        is Number -> value.toInt().toChar()
        else -> error("Expected a character constant; got: $value")
    }
}

/**
 * A floating point literal. Kotlin has no suffix for a double, needs a fraction to infer one
 * and spells the non-finite values as constants of the type.
 *
 * @param value The value
 * @param type  The Kotlin type declaring the non-finite constants
 * @return The literal
 */
private fun asFloatingPointLiteral(value: Any, type: ClassName): CodeBlock {
    val number = value as? Number
        ?: throw IllegalStateException("Expected a floating point constant; got: $value")
    val suffix = if (type == FLOAT) "f" else ""
    val literal = when {
        number.toDouble().isNaN() -> return CodeBlock.of("%T.NaN", type)
        number.toDouble() == Double.POSITIVE_INFINITY -> return CodeBlock.of("%T.POSITIVE_INFINITY", type)
        number.toDouble() == Double.NEGATIVE_INFINITY -> return CodeBlock.of("%T.NEGATIVE_INFINITY", type)
        else -> number.toString()
    }
    if (literal.contains('.') || literal.contains('e') || literal.contains('E')) {
        return CodeBlock.of("%L%L", literal, suffix)
    }
    return CodeBlock.of("%L.0%L", literal, suffix)
}

// Copy from com.squareup.javapoet.Util
internal fun characterLiteralWithoutSingleQuotes(c: Char): String {
    // Kotlin has no \f escape: a form feed is written as a unicode escape, as any other control character
    return when (c) {
        '\b' -> "\\b"
        '\t' -> "\\t"
        '\n' -> "\\n"
        '\r' -> "\\r"
        '\"' -> "\""
        '\'' -> "\\'"
        '\\' -> "\\\\"
        // KotlinPoet writes these two as a space and as a place to wrap the line
        '\u00b7', '\u2662' -> unicodeEscape(c)
        // A surrogate is escaped: unpaired, it has no encoding a source file can hold
        else -> if (Character.isISOControl(c) || Character.isSurrogate(c)) unicodeEscape(c) else c.toString()
    }
}

private fun unicodeEscape(c: Char): String = String.format("\\u%04x", c.code)

/**
 * A string literal. KotlinPoet writes the characters of a string as they are, and a string of several lines as a raw
 * one. A source file cannot hold an unpaired surrogate, and Kotlin reads the carriage return of a raw string as a line
 * break: a string with either is written on one line, with escapes.
 *
 * @param value The string
 * @return The literal
 */
internal fun asStringLiteral(value: String): CodeBlock {
    if (Charsets.UTF_8.newEncoder().canEncode(value) && !('\n' in value && '\r' in value)) {
        // Nested, as KotlinPoet trims the line breaks at the end of a String that is the last argument of an initializer
        return CodeBlock.of("%L", CodeBlock.of("%S", value))
    }
    return CodeBlock.of("%L", escapedStringLiteral(value))
}

/**
 * The string literal of the member of an annotation, or of its default. It is written on one line, as the call that trims the margin of a
 * raw string is no constant. An array and a nested annotation are written as text that KotlinPoet reads again, so the
 * characters it replaces there are escaped too.
 *
 * @param value The string
 * @return The literal
 */
internal fun asAnnotationStringLiteral(value: String): CodeBlock =
    if (value.any { it == '\n' || it == '\u00b7' || it == '\u2662' }) CodeBlock.of("%L", escapedStringLiteral(value))
    else asStringLiteral(value)

private fun escapedStringLiteral(value: String): String =
    value.map { if (it == '"' || it == '$') "\\$it" else characterLiteralWithoutSingleQuotes(it) }
        .joinToString("", "\"", "\"")
