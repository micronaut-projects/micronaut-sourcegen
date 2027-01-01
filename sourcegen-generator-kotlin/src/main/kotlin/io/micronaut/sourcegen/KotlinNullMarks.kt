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
import io.micronaut.sourcegen.model.ExpressionDef.Lambda
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy
import io.micronaut.sourcegen.model.TypeOperations
import java.lang.classfile.Annotation
import java.lang.classfile.AnnotationValue
import java.lang.ref.Reference
import java.lang.reflect.AnnotatedElement
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.TypeVariable
import java.util.Optional
import kotlin.reflect.KType
import kotlin.reflect.KTypeParameter

/*
 * Whether the parameters of a method take null, and its result or a field can be null, as Kotlin sees them.
 */

private val NOT_NULL = setOf("NonNull", "NotNull", "Nonnull", "NonNullDecl", "NonNullType", "RecentlyNonNull")
private val NULLABLE = setOf("Nullable", "CheckForNull", "PossiblyNull", "NullableDecl", "NullableType", "RecentlyNullable")

/** The packages of the annotations Kotlin knows a nullable type and one that is not by, whatever its settings. */
private val KOTLIN_NULLNESS_PACKAGES = setOf(
    "org.jspecify.annotations", "org.jetbrains.annotations", "javax.annotation", "jakarta.annotation", "lombok",
    "androidx.annotation", "android.annotation", "android.support.annotation", "com.android.annotations",
    "edu.umd.cs.findbugs.annotations", "io.reactivex.annotations", "io.reactivex.rxjava3.annotations",
    "org.checkerframework.checker.nullness.qual", "org.checkerframework.checker.nullness.compatqual", "org.eclipse.jdt.annotation", "io.vertx.codegen.annotations"
)
private const val NULL_MARKED = "org.jspecify.annotations.NullMarked"
private const val NULL_UNMARKED = "org.jspecify.annotations.NullUnmarked"

/**
 * Whether a parameter takes `null`, or `null` where nothing tells: one of a member of a Kotlin type that stands for a Java
 * one, one of a compiled Kotlin function whose metadata cannot be read, one declared as a type variable that the receiver
 * fixes or the result names, one of a method a generated definition inherits, and one of a Java class that is not compiled
 * yet or has an annotation that Kotlin reads by its settings.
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
            ?: if (isComparison(owner, objectDef, methodName, parameterTypes.size)) false else null
        isComparison(owner, objectDef, methodName, parameterTypes.size) -> false
        KotlinJavaMappings.isKotlinMember(owner, methodName) -> if (methodName == "equals") true else null
        isDeclaredNotNull(owner, methodName, parameterTypes, index) -> false
        isKotlinClass(owner, generationScope.typeLookup()) ->
            declaresNullableParameter(owner, methodName, parameterTypes, index, generationScope.typeLookup())
        else -> annotationsAllowNull(owner, methodName, parameterTypes, index, nullableResult)
    }
}

/**
 * Whether a method is the one of Kotlin's `Comparable`, which takes no null where Java's is declared to throw for it: called on one, on a
 * generated type that inherits it, or on a type that is not compiled yet and that the compiler knows to be one.
 */
internal fun KotlinWriteContext.isComparison(owner: ClassTypeDef?, objectDef: ObjectDef?, methodName: String?, arity: Int): Boolean {
    if (owner == null || methodName != "compareTo" || arity != 1) {
        return false
    }
    val definition = generationScope.definitionOf(owner, objectDef)
    return if (definition != null) KotlinJavaMappings.inherits(generationScope, definition, Comparable::class.java)
        else owner.name == KotlinJavaMappings.JAVA_COMPARABLE || loadedClass(owner, generationScope.typeLookup()) == null
            && TypeHierarchy.inherits(owner, KotlinJavaMappings.JAVA_COMPARABLE, generationScope.hierarchyLookup())
}

/**
 * Whether a parameter is a variable of the method that Kotlin infers as a nullable type of a value that can be null: one
 * without bounds or with nullable ones, which nothing but parameters of the variable itself names. An `AtomicReference<T>` fixes it, and a result
 * that names it would be nullable where the caller takes no null.
 */
private fun infersNullable(method: MethodDef, index: Int, nullableResult: Boolean): Boolean {
    val name = (TypeHierarchy.unwrap(method.parameters[index].type) as? TypeDef.TypeVariable)?.name
    // A bound that is a variable of the class is the type argument of the receiver, which need not be nullable
    return method.typeVariables.any { it.name == name && isNullableVariable(it, listOf(method), null) }
        && variablesAbove(name, method).all { isFreeVariable(it, method.parameters.map { parameter -> parameter.type }, method.returnType, nullableResult) }
}

/** The names of a variable of a method and of those its bounds name, which are nullable where it is. */
internal fun variablesAbove(name: String?, method: MethodDef): Set<String> = buildSet {
    fun collect(variable: String?) {
        if (variable != null && add(variable)) {
            method.typeVariables.firstOrNull { it.name == variable }?.bounds?.forEach { collect((TypeHierarchy.unwrap(it) as? TypeDef.TypeVariable)?.name) }
        }
    }
    collect(name)
}

/** Whether a parameter is such a variable of a compiled Java method, whose bounds Kotlin takes null for, but of a generic type. */
private fun infersNullable(executable: Executable, index: Int, nullableResult: Boolean): Boolean {
    val variable = executable.genericParameterTypes[index] as? TypeVariable<*>
    if (executable !is Method || variable?.genericDeclaration != executable || variable.bounds.singleOrNull() !is Class<*>) {
        return false
    }
    // Kotlin knows that the result is an `Optional<T & Any>`
    return executable.declaringClass == Optional::class.java && executable.name == "ofNullable"
        || isFreeVariable(variable.name, executable.genericParameterTypes.map { TypeHierarchy.typeDefOf(it) },
            TypeHierarchy.typeDefOf(executable.genericReturnType), nullableResult)
}

private fun isFreeVariable(name: String?, parameterTypes: List<TypeDef>, returnType: TypeDef, nullableResult: Boolean): Boolean =
    !fixesVariable(parameterTypes, name) && (nullableResult && TypeHierarchy.unwrap(returnType) is TypeDef.TypeVariable
        || !TypeOperations.mentionsVariable(returnType) { it == name })

/** Whether one of the parameters fixes a variable of the method, whose type argument is not the common type of the values. */
internal fun fixesVariable(parameterTypes: List<TypeDef>, name: String?): Boolean =
    parameterTypes.any { type -> TypeHierarchy.unwrap(type) !is TypeDef.TypeVariable && TypeOperations.mentionsVariable(type) { it == name } }

/** The names of the types of a signature as a class file has them: a variable is its first bound. */
internal fun erasedNames(parameterTypes: List<TypeDef>): List<String> = parameterTypes.map { TypeHierarchy.erasedName(TypeOperations.erase(it)) }

/** The methods of a compiled class of the name, or its constructors. */
internal fun executablesOf(type: Class<*>, methodName: String?): List<Executable> =
    if (methodName == null || methodName == MethodDef.CONSTRUCTOR) type.declaredConstructors.toList()
    else (type.declaredMethods.toList() + type.methods).filter { it.name == methodName }

/** Whether a parameter of a compiled Java method takes `null` by its annotations, and `null` where the settings of the Kotlin compiler say so. */
private fun KotlinWriteContext.annotationsAllowNull(
    owner: ClassTypeDef?,
    methodName: String?,
    parameterTypes: List<TypeDef>,
    index: Int,
    nullableResult: Boolean
): Boolean? {
    val type = loadedClass(owner ?: return null, generationScope.typeLookup()) ?: return null
    return try {
        val executable = compiledExecutable(type, methodName, parameterTypes)
        val variable = executable?.genericParameterTypes?.getOrNull(index) as? TypeVariable<*>
        when {
            executable == null -> true
            variable != null && !infersNullable(executable, index, nullableResult) -> null
            else -> annotationsAllowNull(executable, index, variable)
        }
    } catch (e: LinkageError) {
        // A type of a signature is not there
        null
    } catch (e: TypeNotPresentException) {
        null
    }
}

/** Whether an annotation of a parameter of a compiled method says that it is not null, whatever a variable it is of stands for: `T & Any` in Kotlin. */
internal fun KotlinWriteContext.isDeclaredNotNull(owner: ClassTypeDef?, methodName: String?, parameterTypes: List<TypeDef>, index: Int): Boolean {
    val type = loadedClass(owner ?: return false, generationScope.typeLookup()) ?: return false
    return try {
        compiledExecutable(type, methodName, parameterTypes)?.let { executable ->
            knownNullness(annotationsOfParameter(executable, index).orEmpty().mapNotNull { nullnessOf(it, executable.declaringClass) })
        } == false
    } catch (e: LinkageError) {
        // A type of a signature is not there
        false
    } catch (e: TypeNotPresentException) {
        false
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

/**
 * Whether the parameter of a method or a constructor takes `null` by its annotations, as Kotlin sees them.
 *
 * @param variable The variable of the method the parameter is of, whose bounds say it where the parameter does not
 */
internal fun annotationsAllowNull(executable: Executable, index: Int, variable: TypeVariable<*>? = null): Boolean? {
    val nullness = (annotationsOfParameter(executable, index) ?: return null).mapNotNull { nullnessOf(it, executable.declaringClass) }
    val ofBounds = variable?.let { annotationsOfBound(it, 0) }.orEmpty().mapNotNull { nullnessOf(it, executable.declaringClass) }
    return knownNullness(nullness) ?: knownNullness(ofBounds) ?: when {
        isNullMarked(executable, executable.declaringClass) -> false
        // The settings of the Kotlin compiler say whether it reads one of another library
        nullness.any { !it.allowsNull } -> null
        else -> true
    }
}

/**
 * Whether Kotlin types the result of a compiled method as nullable, by its annotations. The one of a Java method is of a platform
 * type where nothing says so, and a Kotlin function has the annotation too. Kotlin declares the value of a map and of a reference
 * nullable itself.
 */
internal fun KotlinWriteContext.returnsNullable(owner: ClassTypeDef?, method: MethodDef): Boolean {
    val type = loadedClass(owner ?: return false, generationScope.typeLookup()) ?: return false
    return try {
        compiledExecutable(type, method.name, method.parameters.map { it.type })?.let { executable ->
            (Map::class.java.isAssignableFrom(type) || Reference::class.java.isAssignableFrom(type)) && (executable as? Method)?.genericReturnType is TypeVariable<*>
                || knownNullness(annotationsOfResult(executable).mapNotNull { nullnessOf(it, executable.declaringClass) }) == true
        } == true
    } catch (e: LinkageError) {
        // A type of a signature is not there
        false
    } catch (e: TypeNotPresentException) {
        false
    }
}

/**
 * Whether a lambda takes `null` as its result, or `null` where nothing is known of its interface: one of a compiled Java interface does,
 * whose result is of a platform type where nothing says that it is not null, and one of a generated interface where that is written so.
 */
internal fun KotlinWriteContext.takesNullResult(lambda: Lambda, methodDef: MethodDef, objectDef: ObjectDef?): Boolean? {
    val target = lambda.target
    // Whether the lambda's type gives a nullable type for a variable of its interface, or `null` for a raw one: Kotlin infers it from what the lambda gives
    val givesNullable = { variables: List<String>, name: String? ->
        (lambda.type as? ClassTypeDef.Parameterized)?.typeArguments?.getOrNull(variables.indexOf(name))
            ?.let { it.isNullable || isNullableVariable(it, functionsAround(methodDef, objectDef), objectDef) }
    }
    val definition = generationScope.definitionOf(lambda.type, objectDef)
    if (definition != null) {
        val method = definition.methods.firstOrNull { it.name == target.name && it.parameters.size == target.parameters.size && it.statements.isEmpty() } ?: return null
        // The nullable type of a variable is written as the variable
        return givesNullable(TypeOperations.typeVariablesOf(definition).map { it.name }, (TypeHierarchy.unwrap(method.returnType) as? TypeDef.TypeVariable)?.name)
            ?: (method.returnType.isNullable || returnsNullable(definition, method))
    }
    val type = loadedClass(lambda.type, generationScope.typeLookup()) ?: return null
    return try {
        (type.declaredMethods.toList() + type.methods).firstOrNull { method ->
            Modifier.isAbstract(method.modifiers) && method.name == target.name && method.parameterCount == target.parameters.size
        }?.let { takesNullResult(type, it, givesNullable) }
    } catch (e: LinkageError) {
        // A type of a signature is not there
        null
    } catch (e: TypeNotPresentException) {
        null
    }
}

private fun takesNullResult(type: Class<*>, method: Method, givesNullable: (List<String>, String?) -> Boolean?): Boolean? {
    val known = knownNullness(annotationsOfResult(method).mapNotNull { nullnessOf(it, method.declaringClass) })
    val given = (method.genericReturnType as? TypeVariable<*>)?.let { argumentOf(type, it) }
    val ofLambda = givesNullable(type.typeParameters.map { it.name }, given?.variable?.name)
    return when {
        known != null -> known
        given != null && given.variable == null -> given.allowsNull
        // Kotlin infers no nullable type for a variable whose bound is not
        given?.variable != null && ofLambda == null && !isBoundNullable(given.variable) -> false
        given?.allowsNull == true || !isNullMarked(method, method.declaringClass) && !isKotlin(method.declaringClass) -> true
        given != null -> ofLambda
        else -> false
    }
}

/** Whether a variable of an interface can stand for a nullable type: each of its bounds has to be one. */
private fun isBoundNullable(variable: TypeVariable<*>): Boolean {
    val type = variable.genericDeclaration as Class<*>
    return if (isKotlin(type)) isKotlinBoundNullable(type, variable.name) else variable.bounds.withIndex().all { (index, bound) ->
        knownNullness(annotationsOfBound(variable, index).mapNotNull { nullnessOf(it, type) })
            ?: if (bound is TypeVariable<*>) isBoundNullable(bound) else !isNullMarked(type, type)
    }
}

@Suppress("NO_REFLECTION_IN_CLASS_PATH")
private fun isKotlinBoundNullable(type: Class<*>, variable: String): Boolean = try {
    fun isNullable(parameter: KTypeParameter): Boolean =
        parameter.upperBounds.all { saysNullable(it) ?: isNullable(it.classifier as KTypeParameter) }
    isNullable(type.kotlin.typeParameters.first { it.name == variable })
} catch (e: Throwable) {
    // kotlin-reflect is not there to read it
    true
}

/**
 * What an interface gives for a variable of one it extends.
 *
 * @property variable   Its own variable, or `null` where it gives another type or says whether the one of the variable can be null
 * @property allowsNull Whether the type can be null, or `null` where that is not known, as of a variable
 */
private class TypeArgument(val variable: TypeVariable<*>?, val allowsNull: Boolean? = null)

/** What an interface, or one between them, gives for a variable, or `null` where it does not extend the one that declares it. */
private fun argumentOf(type: Class<*>, variable: TypeVariable<*>): TypeArgument? =
    if (type == variable.genericDeclaration) TypeArgument(variable)
    else type.genericInterfaces.indices.firstNotNullOfOrNull { index ->
        val between = argumentOf(type.interfaces[index], variable)
        if (between?.variable == null) {
            between
        } else {
            val given = argumentOf(type, index, type.interfaces[index].typeParameters.indexOf(between.variable))
            // One of Java between them makes it of a platform type, whatever it is given
            if (between.allowsNull == true && given.variable == null) TypeArgument(null, true) else given
        }
    }

/** What an interface gives for a variable of the one it extends, by their indices. */
private fun argumentOf(type: Class<*>, extended: Int, index: Int): TypeArgument {
    val variable = (type.genericInterfaces[extended] as? ParameterizedType)?.actualTypeArguments?.get(index) as? TypeVariable<*>
    val said = if (isKotlin(type)) givesNullable(type, type.interfaces[extended], index)
        else knownNullness(annotationsOfTypeArgument(type, extended, index).mapNotNull { nullnessOf(it, type) })
    return when {
        // One of Java can be null where nothing says that it is not
        said != null || variable == null -> TypeArgument(null, said ?: if (isKotlin(type)) null else !isNullMarked(type, type))
        else -> TypeArgument(variable, if (isKotlin(type) || isNullMarked(type, type)) null else true)
    }
}

/**
 * Whether a Kotlin interface gives a nullable type for a variable of one it extends, or `null` where that is its own variable, neither
 * `T?` nor `T & Any`, or where kotlin-reflect is not there to read it.
 */
@Suppress("NO_REFLECTION_IN_CLASS_PATH")
private fun givesNullable(type: Class<*>, extended: Class<*>, index: Int): Boolean? = try {
    type.kotlin.supertypes.firstOrNull { it.classifier == extended.kotlin }?.arguments?.get(index)?.type?.let(::saysNullable)
} catch (e: Throwable) {
    null
}

/** Whether a type of Kotlin is nullable, or `null` where it is a variable, neither `T?` nor `T & Any`. */
private fun saysNullable(type: KType): Boolean? =
    if (type.isMarkedNullable) true else if (type.classifier is KTypeParameter && !type.toString().endsWith("& Any")) null else false

private fun isKotlin(type: Class<*>): Boolean = type.isAnnotationPresent(Metadata::class.java)

/** Whether an annotation that Kotlin knows says that a field of a compiled class can be null, or the annotations cannot be read. */
internal fun isDeclaredNullable(type: Class<*>, fieldName: String): Boolean =
    annotationsOfField(type, fieldName)?.let { annotations -> knownNullness(annotations.mapNotNull { nullnessOf(it, type) }) == true } ?: true

/**
 * What an annotation says of a value.
 *
 * @property allowsNull Whether the value can be null
 * @property known      Whether it is one Kotlin knows, whatever its settings
 */
private class Nullness(val allowsNull: Boolean, val known: Boolean)

/** Whether annotations that Kotlin knows say that a value can be null, or `null` where there are none. */
private fun knownNullness(nullness: List<Nullness>): Boolean? =
    nullness.filter { it.known }.let { known -> if (known.isEmpty()) null else known.all { it.allowsNull } }

/** What an annotation of a method, a parameter or a field says, or `null` where it is another one. */
private fun nullnessOf(annotation: Annotation, declaring: Class<*>): Nullness? {
    val name = nameOf(annotation)
    val allowsNull = when (name.substringAfterLast('.').substringAfterLast('$')) {
        in NULLABLE -> true
        in NOT_NULL -> allowsNullWhen(annotation.elements().firstOrNull { it.name().equalsString("when") }?.value())
        else -> null
    }
    // The `@NotNull` of a validated value says nothing of its type
    return allowsNull?.takeUnless { !it && isConstraint(name, declaring.classLoader) }
        ?.let { Nullness(it, name.substringBeforeLast('.', "") in KOTLIN_NULLNESS_PACKAGES) }
}

/** What the `when` of a `@Nonnull` says, which is not null where it has none. */
private fun allowsNullWhen(value: AnnotationValue?): Boolean? = when ((value as? AnnotationValue.OfEnum)?.constantName()?.stringValue()) {
    null, "ALWAYS" -> false
    "UNKNOWN" -> null
    else -> true
}

private fun isConstraint(annotation: String, loader: ClassLoader?): Boolean = try {
    Class.forName(annotation, false, loader).annotations.any { it.annotationClass.simpleName == "Constraint" }
} catch (e: ClassNotFoundException) {
    false
}

/** Whether the closest of a method or a class, the classes it is in, its package and its module that says so is null-marked. */
private fun isNullMarked(element: AnnotatedElement, type: Class<*>): Boolean {
    val scopes = sequenceOf<AnnotatedElement?>(element) + generateSequence(type) { it.enclosingClass } + sequenceOf(type.`package`, type.module)
    return scopes.filterNotNull().firstNotNullOfOrNull { scope ->
        val names = scope.annotations.map { it.annotationClass.java.name }
        if (NULL_MARKED in names) true else if (NULL_UNMARKED in names) false else null
    } == true
}
