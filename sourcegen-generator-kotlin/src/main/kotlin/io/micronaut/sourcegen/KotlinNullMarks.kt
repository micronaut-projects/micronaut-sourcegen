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
import java.lang.reflect.Executable

/*
 * Whether the parameters of a method take null, as Kotlin sees them.
 */

private val NOT_NULL = setOf("NonNull", "NotNull", "Nonnull")
private val NULLABLE = setOf("Nullable", "CheckForNull")

/** The packages of the annotations Kotlin knows a type that is not nullable by, whatever its settings. */
private val KOTLIN_NULLNESS_PACKAGES = setOf(
    "org.jspecify.annotations", "org.jetbrains.annotations", "javax.annotation", "jakarta.annotation", "lombok",
    "androidx.annotation", "android.annotation", "android.support.annotation", "com.android.annotations",
    "edu.umd.cs.findbugs.annotations", "io.reactivex.annotations", "io.reactivex.rxjava3.annotations",
    "org.checkerframework.checker.nullness.qual", "org.eclipse.jdt.annotation"
)
private val COMPILER_ANNOTATIONS = listOf("RuntimeInvisibleParameterAnnotations", "RuntimeInvisibleTypeAnnotations")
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
    val annotations = (executable.parameterAnnotations.getOrNull(index).orEmpty().toList() + typeAnnotations(executable, index))
        .associateWith(::allowsNull)
    val notNull = annotations.filterValues { it == false }.keys
    return when {
        notNull.any { it.annotationClass.java.packageName in KOTLIN_NULLNESS_PACKAGES } -> false
        notNull.isEmpty() && annotations.containsValue(true) -> true
        isNullMarked(executable) -> false
        // The settings of the Kotlin compiler say whether it reads one of another library
        notNull.isNotEmpty() -> null
        NAMES_NOT_NULL.get(executable.declaringClass) -> null
        else -> true
    }
}

/** Whether an annotation says that a value can be null, or `null` where it is another one. */
private fun allowsNull(annotation: Annotation): Boolean? {
    val type = annotation.annotationClass.java
    return when (type.simpleName) {
        in NULLABLE -> true
        // `@Nonnull(when = When.MAYBE)` is of a value that can be null, and the `@NotNull` of a validated one says nothing of its type
        in NOT_NULL -> if (type.annotations.any { it.annotationClass.simpleName == "Constraint" }) null else type.declaredMethods.any { it.name == "when" && it.trySetAccessible() && it.invoke(annotation).toString() != "ALWAYS" }
        else -> null
    }
}

/** What [namesNotNull] read of the classes. */
private val NAMES_NOT_NULL = object : ClassValue<Boolean>() {
    override fun computeValue(type: Class<*>): Boolean = namesNotNull(type)
}

/**
 * Whether the file of a class names an annotation of values that are not null, and annotates parameters or types with
 * some that are not kept at runtime. It does not say of which parameters.
 */
private fun namesNotNull(type: Class<*>): Boolean {
    val file = type.getResourceAsStream("/${type.name.replace('.', '/')}.class")?.use { String(it.readBytes(), Charsets.ISO_8859_1) }
    return file != null && NOT_NULL.any { "/$it;" in file } && COMPILER_ANNOTATIONS.any { it in file }
}

private fun typeAnnotations(executable: Executable, index: Int): List<Annotation> = try {
    executable.annotatedParameterTypes.getOrNull(index)?.annotations.orEmpty().toList()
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
