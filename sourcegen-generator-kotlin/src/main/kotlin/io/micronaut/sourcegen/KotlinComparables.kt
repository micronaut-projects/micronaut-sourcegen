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

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.COMPARABLE
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.STAR
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.WildcardTypeName
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.MethodReferenceExpression
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy

/*
 * The types of `Comparable` in signatures, which Java sees. Kotlin's is one of `in T`: it has no argument for a `Comparable<? extends Number>`, and its
 * wildcards are added and left out by the position. The signature of a generated method has Java's `Comparable` for the first, where its body has a
 * `Comparable<*>`, and a value is cast where it passes from one to the other.
 */

internal val COMPARABLE_OF_JAVA = ClassName("java.lang", "Comparable")
private val SUPPRESS_WILDCARDS = AnnotationSpec.builder(JvmSuppressWildcards::class).build()
private val WILDCARD = AnnotationSpec.builder(JvmWildcard::class).build()

/** A generic type with its arguments. */
internal fun KotlinWriteContext.parameterizedType(name: ClassName, arguments: List<TypeName>): TypeName {
    val argument = arguments.first()
    return when {
        name != COMPARABLE || argument !is WildcardTypeName || argument.inTypes.isNotEmpty() -> name.parameterizedBy(arguments)
        writesJavaType && argument != STAR && argument.outTypes != listOf(ANY) -> COMPARABLE_OF_JAVA.parameterizedBy(arguments)
        else -> name.parameterizedBy(STAR)
    }
}

/** A type of a signature that has Java's `Comparable`. */
internal fun KotlinWriteContext.asTypeOfJava(typeDef: TypeDef, objectDef: ObjectDef?, methodDef: MethodDef): TypeName {
    writesJavaType = true
    try {
        return asType(typeDef, objectDef, methodDef)
    } finally {
        writesJavaType = false
    }
}

/** A value of a body cast to the type of a signature that has Java's `Comparable`. */
internal fun KotlinWriteContext.castToTypeOfJava(value: CodeBlock, type: TypeDef, objectDef: ObjectDef?, methodDef: MethodDef): CodeBlock =
    CodeBlock.of("(%L) as %T", value, asTypeOfJava(type, objectDef, methodDef))

/** Whether a type names a `Comparable<? extends Number>`. */
internal fun namesComparableOfJava(type: TypeDef): Boolean = when (val named = TypeHierarchy.unwrap(type)) {
    is TypeDef.Array -> namesComparableOfJava(named.componentType)
    is TypeDef.Wildcard -> (named.upperBounds + named.lowerBounds).any(::namesComparableOfJava)
    is ClassTypeDef.Parameterized -> named.typeArguments.any { argument ->
        namesComparableOfJava(argument) || named.rawType.name == KotlinJavaMappings.JAVA_COMPARABLE
            && argument is TypeDef.Wildcard && argument.lowerBounds.isEmpty() && argument.upperBounds.any { it != TypeDef.OBJECT }
    }
    else -> false
}

/**
 * Whether a generated function has Java's `Comparable` in a part of its signature: one that overrides another has what that one has.
 *
 * @param part The result or a parameter of a method
 */
internal fun KotlinWriteContext.declaresComparableOfJava(objectDef: ObjectDef?, method: MethodDef, part: (MethodDef) -> TypeDef): Boolean =
    !method.isConstructor && namesComparableOfJava(part(method))
        && (objectDef == null || !method.isOverride || inheritedType(objectDef, method, part)?.let(::namesComparableOfJava) != false)

/**
 * The type with Java's `Comparable` that the method of a type, which is called or implemented by a lambda, has in a part of its signature, or `null` where
 * that has Kotlin's: a method of a compiled type has for Kotlin, and so has one whose type is an argument of the receiver.
 */
internal fun KotlinWriteContext.typeOfJava(type: TypeDef?, objectDef: ObjectDef?, method: MethodDef, part: (MethodDef) -> TypeDef): TypeDef? =
    if (type == null || method.isConstructor) null else (declaredType(type, objectDef, method, part) ?: part(method)).takeIf(::namesComparableOfJava)

/**
 * The type a reference to a method converts a part of its signature to, where one of the method and the interface has Java's `Comparable` and the other
 * has Kotlin's, or `null` where both have the same.
 *
 * @param taken Whether the method takes the part, and the interface gives it
 */
internal fun KotlinWriteContext.convertedComparable(
    owner: ClassTypeDef?,
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    reference: MethodReferenceExpression,
    taken: Boolean,
    part: (MethodDef) -> TypeDef
): TypeName? {
    val ofMethod = typeOfJava(owner, objectDef, reference.method(), part)
    val ofInterface = typeOfJava(reference.type(), objectDef, reference.target(), part)
    if ((ofMethod == null) == (ofInterface == null)) {
        return null
    }
    return (if (taken) ofMethod else ofInterface)?.let { asTypeOfJava(it, objectDef, methodDef) } ?: asType(part(reference.method()), objectDef, methodDef)
}

private fun KotlinWriteContext.inheritedType(definition: ObjectDef, method: MethodDef, part: (MethodDef) -> TypeDef): TypeDef? =
    TypeHierarchy.superTypesOf(definition).firstNotNullOfOrNull { declaredType(it, null, method, part) }

/** The type a method of a type or of one of its supertypes declares, an `Object` where it has Kotlin's `Comparable`, or `null` where none is known to declare it. */
private fun KotlinWriteContext.declaredType(type: TypeDef, objectDef: ObjectDef?, method: MethodDef, part: (MethodDef) -> TypeDef): TypeDef? {
    val definition = generationScope.definitionOf(TypeHierarchy.unwrap(type) as? ClassTypeDef, objectDef)
    if (definition != null) {
        val declared = declaredCallee(definition, method.name, method.parameters.map { it.type })
            ?: definition.methods.firstOrNull { it.name == method.name && it.parameters.size == method.parameters.size }
            ?: return inheritedType(definition, method, part)
        return if (declaresComparableOfJava(definition, declared, part)) part(declared) else TypeDef.OBJECT
    }
    val loaded = loadedClass(type, generationScope.typeLookup())
    val isOfKotlin = if (loaded == null) namesComparableOfJava(type)
        else loaded.methods.any { it.name == method.name && it.parameterCount == method.parameters.size }
    return if (isOfKotlin) TypeDef.OBJECT else null
}

/**
 * A type as a declaration names it, so that Java sees the wildcards of the model: Kotlin adds one to the argument of a `Comparable` that is taken, and
 * leaves out the one of a `Comparable` that is given.
 *
 * @param type  The type
 * @param taken Whether the declaration takes a value, as a parameter does
 */
internal fun withJavaWildcards(type: TypeName, taken: Boolean): TypeName = when {
    type is ParameterizedTypeName -> {
        val comparable = type.rawType == COMPARABLE
        val arguments = type.typeArguments.map { argument ->
            // What a Comparable is given is taken by it
            val named = withJavaWildcards(argument, taken || comparable)
            when {
                !comparable -> named
                named is WildcardTypeName -> if (named.inTypes.isEmpty()) named else WildcardTypeName.consumerOf(annotated(named.inTypes.single(), WILDCARD))
                else -> if (taken) annotated(named, SUPPRESS_WILDCARDS) else named
            }
        }
        if (arguments == type.typeArguments) type else type.copy(type.isNullable, type.annotations, type.tags, arguments)
    }
    type !is WildcardTypeName || type == STAR -> type
    type.inTypes.isNotEmpty() -> WildcardTypeName.consumerOf(withJavaWildcards(type.inTypes.single(), taken))
    else -> WildcardTypeName.producerOf(withJavaWildcards(type.outTypes.single(), taken))
}

private fun annotated(type: TypeName, annotation: AnnotationSpec): TypeName = type.copy(type.isNullable, type.annotations + annotation, type.tags)

/**
 * Whether a method is the one of Kotlin's `Comparable`, which takes no null where Java's is declared to throw for it: called on one, on a generated type
 * that inherits it, or on a type that is not compiled yet and that the compiler knows to be one. An overload for another type is not.
 */
internal fun KotlinWriteContext.isComparison(owner: ClassTypeDef?, objectDef: ObjectDef?, methodName: String?, parameterTypes: List<TypeDef>?): Boolean {
    val parameterType = parameterTypes?.singleOrNull()
    if (owner == null || methodName != "compareTo" || parameterType == null) {
        return false
    }
    if (owner.name == KotlinJavaMappings.JAVA_COMPARABLE) {
        return true
    }
    val definition = generationScope.definitionOf(owner, objectDef)
    val comparable = if (definition != null) KotlinJavaMappings.inherits(generationScope, definition, Comparable::class.java)
        else loadedClass(owner, generationScope.typeLookup()) == null
            && TypeHierarchy.inherits(owner, KotlinJavaMappings.JAVA_COMPARABLE, generationScope.hierarchyLookup())
    val type = TypeHierarchy.asSupertype(definition?.asTypeDef() ?: owner, KotlinJavaMappings.JAVA_COMPARABLE, generationScope.hierarchyLookup())
    val compared = (type as? ClassTypeDef.Parameterized)?.typeArguments?.single() as? ClassTypeDef
    return comparable && (compared == null || parameterType == TypeDef.OBJECT || TypeHierarchy.erasedName(parameterType) == TypeHierarchy.erasedName(compared))
}
