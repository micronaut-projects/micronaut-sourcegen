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
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Executable

/*
 * The parameters of compiled Java methods that Kotlin does not see as platform types, as they are annotated.
 */

private val NOT_NULL = setOf("NonNull", "NotNull", "Nonnull")
private const val NULL_MARKED = "org.jspecify.annotations.NullMarked"
private const val NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked"

/**
 * Whether a parameter of a compiled Java method is annotated not to be null, itself or where the method is declared, so
 * that Kotlin rejects a nullable value. An annotation that is not kept at runtime is not seen.
 */
internal fun KotlinWriteContext.refusesNull(owner: ClassTypeDef?, methodName: String?, parameterTypes: List<TypeDef>, index: Int): Boolean {
    val type = loadedClass(owner ?: return false, generationScope.typeLookup()) ?: return false
    val erased = parameterTypes.map { TypeHierarchy.erasedName(it, null) }
    return try {
        val executables: List<Executable> = if (methodName == null || methodName == MethodDef.CONSTRUCTOR) {
            type.declaredConstructors.toList()
        } else {
            (type.declaredMethods.toList() + type.methods).filter { it.name == methodName }
        }
        executables.any { executable -> executable.parameterTypes.map { it.typeName } == erased && refusesNull(executable, index) }
    } catch (e: LinkageError) {
        // A type of a signature is not there
        false
    }
}

/** Whether the parameter of a method or a constructor is annotated not to be null, itself or where it is declared. */
internal fun refusesNull(executable: Executable, index: Int): Boolean {
    val annotations = (executable.parameterAnnotations.getOrNull(index).orEmpty().toList() + typeAnnotations(executable, index))
        .map { it.annotationClass.java.simpleName }
    return annotations.any { it in NOT_NULL } || "Nullable" !in annotations && isNullMarked(executable)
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
