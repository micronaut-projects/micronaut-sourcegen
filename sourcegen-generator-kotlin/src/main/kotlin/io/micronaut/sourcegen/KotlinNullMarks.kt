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

import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy
import io.micronaut.sourcegen.model.TypeOperations
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.AnnotatedType
import java.lang.reflect.Executable

/*
 * Whether the parameters of a method take null, as Kotlin sees them.
 */

private val NOT_NULL = setOf("NonNull", "NotNull", "Nonnull")
private val NULLABLE = setOf("Nullable", "CheckForNull")

/** The packages of the annotations Kotlin knows a nullable type and one that is not by, whatever its settings. */
private val KOTLIN_NULLNESS_PACKAGES = setOf(
    "org.jspecify.annotations", "org.jetbrains.annotations", "javax.annotation", "jakarta.annotation", "lombok",
    "androidx.annotation", "android.annotation", "android.support.annotation", "com.android.annotations",
    "edu.umd.cs.findbugs.annotations", "io.reactivex.annotations", "io.reactivex.rxjava3.annotations",
    "org.checkerframework.checker.nullness.qual", "org.eclipse.jdt.annotation", "io.vertx.codegen.annotations"
)
private const val COMPILER_TYPE_ANNOTATIONS = "RuntimeInvisibleTypeAnnotations"
private const val NULL_MARKED = "org.jspecify.annotations.NullMarked"
private const val NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked"

/**
 * Whether a parameter takes `null`, or `null` where nothing tells: one of a member of a Kotlin
 * type that stands for a Java one, one of a compiled Kotlin function whose metadata cannot be read, one a compiled method declares as a type variable, which
 * Kotlin infers from the value or the receiver fixes, one of a method a generated definition inherits, and one of a Java
 * class that is not compiled yet or has annotations that only its file tells.
 *
 * @param nullableResult Whether the result of the call can be null, so that a variable that is its type can be too
 */
internal fun KotlinWriteContext.takesNullOrUnknown(
    owner: ClassTypeDef?,
    objectDef: ObjectDef?,
    methodName: String?,
    parameterTypes: List<TypeDef>,
    declaredType: TypeDef?,
    index: Int,
    nullableResult: Boolean
): Boolean? {
    val definition = generationScope.definitionOf(owner, objectDef)
    return when {
        parameterTypes[index].isPrimitive -> false
        parameterTypes[index].isNullable || declaredType?.isNullable == true -> true
        definition != null -> declaredCallee(definition, methodName.orEmpty(), parameterTypes)
            ?.let { takesNull(owner, objectDef, methodName, parameterTypes, index) || infersNullable(it, index, nullableResult) }
        KotlinJavaMappings.isKotlinMember(owner, methodName) -> if (methodName == "equals") true else null
        isKotlinClass(owner, generationScope.typeLookup()) ->
            declaresNullableParameter(owner, methodName, parameterTypes, index, generationScope.typeLookup())
        declaredType != null && TypeHierarchy.unwrap(declaredType) is TypeDef.TypeVariable -> null
        else -> annotationsAllowNull(owner, methodName, parameterTypes, index)
    }
}

/**
 * Whether a parameter is a variable of the method that Kotlin infers as a nullable type of a value that can be null: one
 * without bounds, which nothing but parameters of the variable itself names. An `AtomicReference<T>` fixes it, and a result
 * that names it would be nullable where the caller takes no null.
 */
private fun infersNullable(method: MethodDef, index: Int, nullableResult: Boolean): Boolean {
    val name = (TypeHierarchy.unwrap(method.parameters[index].type) as? TypeDef.TypeVariable)?.name
    return method.typeVariables.any { it.name == name && it.bounds.isEmpty() } && !fixesVariable(method.parameters.map { it.type }, name)
        && (nullableResult && TypeHierarchy.unwrap(method.returnType) is TypeDef.TypeVariable || !TypeOperations.mentionsVariable(method.returnType) { it == name })
}

/** Whether one of the parameters fixes a variable of the method, whose type argument is not the common type of the values. */
internal fun fixesVariable(parameterTypes: List<TypeDef>, name: String?): Boolean =
    parameterTypes.any { type -> TypeHierarchy.unwrap(type) !is TypeDef.TypeVariable && TypeOperations.mentionsVariable(type) { it == name } }

/** The names of the types of a signature as a class file has them: a variable is its first bound. */
internal fun erasedNames(parameterTypes: List<TypeDef>): List<String> = parameterTypes.map { TypeHierarchy.erasedName(TypeOperations.erase(it)) }

/** The methods of a compiled class of the name, or its constructors. */
internal fun executablesOf(type: Class<*>, methodName: String?): List<Executable> =
    if (methodName == null || methodName == MethodDef.CONSTRUCTOR) type.declaredConstructors.toList()
    else (type.declaredMethods.toList() + type.methods).filter { it.name == methodName }

/** Whether a parameter of a compiled Java method takes `null` by its annotations, and `null` where they cannot all be read. */
private fun KotlinWriteContext.annotationsAllowNull(owner: ClassTypeDef?, methodName: String?, parameterTypes: List<TypeDef>, index: Int): Boolean? {
    val type = loadedClass(owner ?: return null, generationScope.typeLookup()) ?: return null
    return try {
        val executable = compiledExecutable(type, methodName, parameterTypes)
        if (executable == null) true else annotationsAllowNull(executable, index)
    } catch (e: LinkageError) {
        // A type of a signature is not there
        null
    }
}

private fun compiledExecutable(type: Class<*>, methodName: String?, parameterTypes: List<TypeDef>): Executable? {
    val erased = erasedNames(parameterTypes)
    return executablesOf(type, methodName).firstOrNull { executable -> executable.parameterTypes.map { it.typeName } == erased }
}

/** The names of the type variables the invoked method declares, generated or compiled: none where it is not known. */
internal fun KotlinWriteContext.declaredVariables(owner: ClassTypeDef?, objectDef: ObjectDef?, methodName: String, parameterTypes: List<TypeDef>): List<String> =
    generationScope.definitionOf(owner, objectDef)?.let { definition -> declaredCallee(definition, methodName, parameterTypes)?.typeVariables?.map { it.name } }
        ?: try {
            owner?.let { loadedClass(it, generationScope.typeLookup()) }?.let { compiledExecutable(it, methodName, parameterTypes) }?.typeParameters?.map { it.name }
        } catch (e: LinkageError) {
            // A type of a signature is not there
            null
        }.orEmpty()

/** Whether the parameter of a method or a constructor takes `null` by its annotations, as Kotlin sees them. */
internal fun annotationsAllowNull(executable: Executable, index: Int): Boolean? {
    val annotations = executable.parameterAnnotations.getOrNull(index).orEmpty().toList() + typeAnnotations { executable.annotatedParameterTypes.getOrNull(index) }
    val nullness = annotations.mapNotNull(::allowsNull)
    return knownNullness(annotations) ?: when {
        isNullMarked(executable) -> false
        // The settings of the Kotlin compiler say whether it reads one of another library
        false in nullness -> null
        true in nullness -> true
        FILE_ANNOTATIONS.get(executable.declaringClass).notNullParameters -> null
        else -> true
    }
}

/**
 * Whether Kotlin types the result of a compiled Java method as nullable, and `null` where its class has annotations that only
 * its file tells. It is of a platform type where nothing says so.
 */
internal fun KotlinWriteContext.returnsNullable(owner: ClassTypeDef?, method: MethodDef): Boolean? {
    val type = loadedClass(owner ?: return false, generationScope.typeLookup()) ?: return false
    return try {
        val executable = compiledExecutable(type, method.name, method.parameters.map { it.type }) ?: return false
        knownNullness(executable.annotations.toList() + typeAnnotations { executable.annotatedReturnType }) ?: when {
            isNullMarked(executable) -> false
            FILE_ANNOTATIONS.get(executable.declaringClass).nullableResults -> null
            else -> false
        }
    } catch (e: LinkageError) {
        // A type of a signature is not there
        null
    }
}

/** Whether annotations that Kotlin knows say that a value can be null, or `null` where none does. */
private fun knownNullness(annotations: List<Annotation>): Boolean? =
    annotations.filter { it.annotationClass.java.packageName in KOTLIN_NULLNESS_PACKAGES }.mapNotNull(::allowsNull)
        .let { nullness -> if (nullness.isEmpty()) null else nullness.all { it } }

/** Whether an annotation says that a value can be null, or `null` where it is another one. */
private fun allowsNull(annotation: Annotation): Boolean? {
    val type = annotation.annotationClass.java
    return when (type.simpleName) {
        in NULLABLE -> true
        // The `@NotNull` of a validated value says nothing of its type, and `@Nonnull(when = When.MAYBE)` is of one that can be null
        in NOT_NULL -> if (type.annotations.any { it.annotationClass.simpleName == "Constraint" }) null
            else type.declaredMethods.any { it.name == "when" && it.trySetAccessible() && it.invoke(annotation).toString() != "ALWAYS" }
        else -> null
    }
}

/**
 * What the file of a class tells of the annotations that are not kept at runtime: whether it names one of values that are not
 * null and annotates parameters, or one of values that can be null and annotates methods. It does not say which.
 */
private class FileAnnotations(type: Class<*>) {
    val notNullParameters: Boolean
    val nullableResults: Boolean

    init {
        val file = type.getResourceAsStream("/${type.name.replace('.', '/')}.class")?.use { String(it.readBytes(), Charsets.ISO_8859_1) }.orEmpty()
        val names = { annotations: Set<String>, attribute: String ->
            annotations.any { "/$it;" in file } && (attribute in file || COMPILER_TYPE_ANNOTATIONS in file)
        }
        notNullParameters = names(NOT_NULL, "RuntimeInvisibleParameterAnnotations")
        nullableResults = names(NULLABLE, "RuntimeInvisibleAnnotations")
    }
}

private val FILE_ANNOTATIONS = object : ClassValue<FileAnnotations>() {
    override fun computeValue(type: Class<*>) = FileAnnotations(type)
}

private fun typeAnnotations(type: () -> AnnotatedType?): List<Annotation> = try {
    type()?.annotations.orEmpty().toList()
} catch (e: TypeNotPresentException) {
    // A type of the generic signature is not there
    emptyList()
}

/** Whether the closest of the method, its classes, its package and its module that says so is null-marked. */
private fun isNullMarked(executable: Executable): Boolean {
    val type = executable.declaringClass
    val scopes = sequenceOf<AnnotatedElement?>(executable) + generateSequence(type) { it.enclosingClass } + sequenceOf(type.`package`, type.module)
    return scopes.filterNotNull().firstNotNullOfOrNull { scope ->
        val names = scope.annotations.map { it.annotationClass.java.name }
        if (NULL_MARKED in names) true else if (NULL_UNMARKED in names) false else null
    } == true
}
