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
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.WildcardTypeName
import io.micronaut.inject.ast.ClassElement
import io.micronaut.inject.ast.ElementQuery
import io.micronaut.inject.ast.GenericPlaceholderElement
import io.micronaut.inject.ast.MemberElement
import io.micronaut.inject.ast.MethodElement
import io.micronaut.inject.ast.WildcardElement
import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.MethodReferenceExpression
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy
import java.lang.reflect.Executable
import java.lang.reflect.Field
import java.lang.reflect.GenericDeclaration
import java.lang.reflect.Member
import java.lang.reflect.Method
import java.lang.reflect.Type
import javax.lang.model.element.Modifier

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
internal fun KotlinWriteContext.asTypeOfJava(
    typeDef: TypeDef,
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    staticContext: Boolean = methodDef?.modifiers?.contains(Modifier.STATIC) == true
): TypeName {
    writesJavaType = true
    try {
        return asType(typeDef, objectDef, methodDef, staticContext)
    } finally {
        writesJavaType = false
    }
}

/** A value of a body cast to the type of a signature, where that has Java's `Comparable`. */
internal fun castToTypeOfJava(value: CodeBlock, type: TypeName?, nullable: Boolean = type?.isNullable == true): CodeBlock =
    if (type == null) value else CodeBlock.of("(%L) as %T", value, type.copy(nullable = nullable))

/** A type of the signature of a method as it is declared there. */
internal fun KotlinWriteContext.declaredType(type: TypeDef, objectDef: ObjectDef?, method: MethodDef, part: SignaturePart): TypeName =
    if (declaresComparableOfJava(objectDef, method, part)) asTypeOfJava(type, objectDef, method) else asType(type, objectDef, method)

/** What gives a parameter that has Java's `Comparable` Kotlin's type in the statements that follow. */
internal fun asParameterOfKotlin(name: String, type: TypeName): CodeBlock = CodeBlock.of("val %N = %N as %T\n", name, name, type)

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

private fun isComparable(type: TypeDef): Boolean = TypeHierarchy.erasedName(type) == KotlinJavaMappings.JAVA_COMPARABLE

/**
 * A part of a declaration that has a type, as the model uses it: the result or a parameter of a method, or a field.
 *
 * @property name           The name of the method, `<init>` for a constructor, or of the field
 * @property parameterTypes The types of the parameters of the method, or `null` for a field
 * @property index          The index of the parameter, or `null` for the result
 * @property type           The type
 */
internal class SignaturePart(val name: String, val parameterTypes: List<TypeDef>?, val index: Int?, val type: TypeDef) {

    /** The part of a method. */
    fun of(method: MethodDef): TypeDef = if (index == null) method.returnType else method.parameters[index].type

    companion object {
        fun resultOf(method: MethodDef) = SignaturePart(nameOf(method), method.parameters.map { it.type }, null, method.returnType)

        fun parameterOf(method: MethodDef, index: Int) = SignaturePart(nameOf(method), method.parameters.map { it.type }, index, method.parameters[index].type)

        private fun nameOf(method: MethodDef) = if (method.isConstructor) MethodDef.CONSTRUCTOR else method.name
    }
}

/**
 * What declares a part of a signature.
 *
 * @property type       The type it is declared with
 * @property ofJava     Whether that has Java's `Comparable`
 * @property owner      The name of the type that declares it, or `null`
 * @property definition The generated definition that declares it, or `null`
 * @property method     The method of the definition, or one that declares the variables of the type and of the method that are not generated, or `null`
 * @property inferred   The names of the variables of the method, which a call infers
 */
private class Declaration(val type: TypeDef, val ofJava: Boolean, val owner: String?, val definition: ObjectDef?, val method: MethodDef?, val inferred: List<String>) {

    /** One that is not generated and has Kotlin's `Comparable`, or none. */
    constructor(type: TypeDef, ofMethod: List<TypeDef.TypeVariable> = emptyList()) : this(type, false, null, null, null, ofMethod.map { it.name })

    /** One of a definition. */
    constructor(type: TypeDef, ofJava: Boolean, definition: ObjectDef, method: MethodDef? = null)
        : this(type, ofJava, definition.asTypeDef().name, definition, method, method?.typeVariables.orEmpty().map { it.name })

    /** One that is not generated and has Java's. */
    constructor(type: TypeDef, owner: String, ofOwner: List<TypeDef.TypeVariable>, ofMethod: List<TypeDef.TypeVariable>)
        : this(type, true, owner, null, MethodDef.builder("scope").addTypeVariables(ofMethod + ofOwner).build(), ofMethod.map { it.name })
}

/** How the types of the parameters that the model names tell a member of the name: as they are erased, as what is generic takes them, or by their number. */
private enum class Match { ERASED, GENERIC, NUMBER }

/** Whether a generated function has Java's `Comparable` in a part of its signature: one that overrides another has what that one has. */
internal fun KotlinWriteContext.declaresComparableOfJava(objectDef: ObjectDef?, method: MethodDef, part: SignaturePart): Boolean =
    namesComparableOfJava(part.type) && (objectDef == null || !method.isOverride || declarationOf(part, listOf(Match.ERASED, Match.GENERIC)) { inherited(objectDef, part, it) }?.ofJava != false)

/**
 * The type with Java's `Comparable` that a part of the signature of a member has, or `null` where that has Kotlin's: a compiled member of Java has for
 * Kotlin, and so has one whose type is an argument of the receiver.
 *
 * @param receiver  The type whose member is called, read or written, or implemented by a lambda
 * @param objectDef The definition it is used in
 * @param methodDef The method it is used in
 * @param part      The part, as the model uses it
 * @param passed    The type of the value that is passed, which tells what a variable of the method is
 */
internal fun KotlinWriteContext.typeOfJava(
    receiver: ClassTypeDef?,
    objectDef: ObjectDef?,
    methodDef: MethodDef?,
    part: SignaturePart,
    passed: TypeDef? = null
): TypeName? {
    // Only a generated type can have it where the model names a type that is no `Comparable`
    if (receiver == null || !namesComparableOfJava(part.type) && generationScope.definitionOf(receiver, objectDef) == null && !isComparable(part.type)) {
        return null
    }
    // The types of a call can be those of its arguments
    val declaration = declarationOf(part, Match.entries) { find(receiver, objectDef, part, it) }
    return when {
        declaration?.ofJava == false || declaration == null && !namesComparableOfJava(part.type) -> null
        declaration == null -> asTypeOfJava(part.type, objectDef, methodDef)
        passed != null && namesComparableOfJava(passed) && declaration.inferred.isNotEmpty() ->
            asTypeOfJava(passed, objectDef, methodDef).copy(nullable = declaration.type.isNullable)
        else -> typeOfReceiver(receiver, objectDef, methodDef, declaration)
    }
}

/** What a method is declared to give, or `null` where it is not known: the type with the variables it names, and the names of all that the method has. */
internal fun KotlinWriteContext.declaredResult(receiver: ClassTypeDef?, objectDef: ObjectDef?, method: MethodDef): Pair<TypeDef, List<String>>? {
    val part = SignaturePart.resultOf(method)
    return receiver?.let { type -> declarationOf(part, Match.entries) { find(type, objectDef, part, it) } }?.let { it.type to it.inferred }
}

/** The type a part is declared with, as it is for a receiver, whose arguments its variables are. */
private fun KotlinWriteContext.typeOfReceiver(receiver: ClassTypeDef, objectDef: ObjectDef?, methodDef: MethodDef?, declaration: Declaration): TypeName {
    val arguments = declaration.owner?.let { TypeHierarchy.asSupertype(receiver, it, generationScope.hierarchyLookup()) }
        ?.let { TypeHierarchy.typeArguments(it, generationScope.hierarchyLookup()) }.orEmpty()
        .mapValues { (_, argument) -> (argument as? TypeDef.Wildcard)?.upperBounds?.firstOrNull() ?: argument }
    val own = declaration.definition != null && declaration.definition === objectDef
    return withArguments(asTypeOfJava(declaration.type, declaration.definition, declaration.method)) { variable ->
        if (variable.name in declaration.inferred) null else arguments[variable.name]?.let { asType(it, objectDef, methodDef) } ?: variable.takeIf { own }
    }
}

/**
 * The type a reference to a method converts a part of its signature to, where one of the method and the interface has Java's `Comparable` and the other
 * has Kotlin's, or `null` where both have the same.
 *
 * @param index The index of a parameter, which the method takes of the interface, or `null` for the result, which the interface takes of the method
 */
internal fun KotlinWriteContext.convertedComparable(
    owner: ClassTypeDef?,
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    reference: MethodReferenceExpression,
    index: Int?
): TypeName? {
    fun partOf(method: MethodDef) = if (index == null) SignaturePart.resultOf(method) else SignaturePart.parameterOf(method, index)
    val part = partOf(reference.method())
    val ofMethod = typeOfJava(owner, objectDef, methodDef, part)
    val ofInterface = typeOfJava(reference.type(), objectDef, methodDef, partOf(reference.target()))
    if ((ofMethod == null) == (ofInterface == null)) {
        return null
    }
    return (if (index == null) ofInterface else ofMethod) ?: asType(part.type, objectDef, methodDef)
}

/** The declaration of a part: the one of the very signature, wherever it is inherited from, before one that is generic. */
private fun declarationOf(part: SignaturePart, matches: List<Match>, find: (Match) -> Declaration?): Declaration? =
    if (part.parameterTypes == null) find(Match.NUMBER) else matches.firstNotNullOfOrNull(find)

private fun KotlinWriteContext.inherited(definition: ObjectDef, part: SignaturePart, match: Match): Declaration? =
    TypeHierarchy.superTypesOf(definition).firstNotNullOfOrNull { find(it, null, part, match) }

/** The declaration of a part in a type or in one of its supertypes, or `null` where none is known to declare it. */
private fun KotlinWriteContext.find(type: TypeDef, objectDef: ObjectDef?, part: SignaturePart, match: Match): Declaration? {
    val definition = generationScope.definitionOf(TypeHierarchy.unwrap(type) as? ClassTypeDef, objectDef)
    if (definition != null) {
        return declared(definition, part, match) ?: if (part.name == MethodDef.CONSTRUCTOR) null else inherited(definition, part, match)
    }
    // A constructor is one of the type, also where none is found
    val notFound = if (match == Match.NUMBER && part.name == MethodDef.CONSTRUCTOR) Declaration(part.type) else null
    val loaded = loadedClass(type, generationScope.typeLookup())
    if (loaded != null) {
        return declared(loaded, part, match) ?: notFound
    }
    val element = (type as? ClassTypeDef)?.let { generationScope.typeLookup().classElement(it.name) }
    return when {
        element != null -> declared(element, part, match) ?: notFound
        // One that has it as an argument
        match != Match.ERASED && namesComparableOfJava(type) -> Declaration(part.type)
        else -> null
    }
}

private fun KotlinWriteContext.declared(definition: ObjectDef, part: SignaturePart, match: Match): Declaration? {
    val types = part.parameterTypes
    if (types == null) {
        val fields = (definition as? ClassDef)?.fields ?: (definition as? EnumDef)?.fields.orEmpty()
        val type = fields.firstOrNull { it.name == part.name }?.type ?: definition.properties.firstOrNull { it.name == part.name }?.type
        return type?.let { Declaration(it, namesComparableOfJava(it), definition) }
    }
    val named = definition.methods.filter { it.name == part.name && it.parameters.size == types.size }
    val method = when (match) {
        Match.ERASED -> declaredCallee(definition, part.name, types)
        Match.GENERIC -> named.firstOrNull { method -> types.indices.all { takes(method.parameters[it].type, types[it]) } }
        Match.NUMBER -> named.singleOrNull()
    }
    if (method != null) {
        val own = if (part.index == null) SignaturePart.resultOf(method) else SignaturePart.parameterOf(method, part.index)
        return Declaration(own.type, declaresComparableOfJava(definition, method, own), definition, method)
    }
    // The constructor that is not declared takes the properties
    val type = if (match == Match.ERASED || part.name != MethodDef.CONSTRUCTOR || part.index == null) null
        else definition.properties.takeIf { it.size == types.size }?.get(part.index)?.type
    return type?.let { Declaration(it, namesComparableOfJava(it), definition) }
}

/** The declaration of a part in a compiled type, or `null` where that declares no such member. */
private fun KotlinWriteContext.declared(loaded: Class<*>, part: SignaturePart, match: Match): Declaration? = try {
    membersOf(loaded, part, match).minByOrNull { it.isSynthetic }?.let { declared(it, part) }
} catch (e: LinkageError) {
    // One that names a type which is not there
    if (match == Match.ERASED) null else Declaration(part.type)
} catch (e: TypeNotPresentException) {
    if (match == Match.ERASED) null else Declaration(part.type)
}

/** The fields of the name, or the constructors or methods that match the types of the parameters. */
private fun membersOf(loaded: Class<*>, part: SignaturePart, match: Match): List<Member> {
    val types = part.parameterTypes
    val classes = generateSequence(loaded) { it.superclass }
    if (types == null) {
        return classes.flatMap { it.declaredFields.asSequence() }.filter { it.name == part.name }.toList()
    }
    val executables: List<Executable> = if (part.name == MethodDef.CONSTRUCTOR) loaded.declaredConstructors.toList()
        else (classes.flatMap { it.declaredMethods.asSequence() } + loaded.methods).filter { it.name == part.name }.toList()
    val named = executables.filter { it.parameterCount == types.size }
    return when (match) {
        Match.ERASED -> named.filter { executable -> types.indices.all { takes(TypeHierarchy.typeDefOf(executable.parameterTypes[it]), types[it]) } }
        Match.GENERIC -> named.filter { executable -> types.indices.all { takes(TypeHierarchy.typeDefOf(typeOfParameter(executable, it)), types[it]) } }
        Match.NUMBER -> named.takeIf { overloads -> overloads.filter { !it.isSynthetic }.distinctBy { it.parameterTypes.toList() }.size == 1 }.orEmpty()
    }
}

/** A compiled member has Kotlin's `Comparable` for the one of Java: only a declaration of Kotlin that names Java's has an argument for it. */
private fun KotlinWriteContext.declared(member: Member, part: SignaturePart): Declaration {
    val type = when {
        member is Field -> member.genericType
        member is Executable && part.index != null -> typeOfParameter(member, part.index)
        else -> (member as? Method)?.genericReturnType
    }?.let { TypeHierarchy.typeDefOf(it) }
    val owner = member.declaringClass
    if (type == null || !namesComparableOfJava(type) || !owner.isAnnotationPresent(Metadata::class.java)) {
        return Declaration(type ?: part.type, variablesOf(member as? GenericDeclaration))
    }
    // The signature does not say whether null is taken
    val types = part.parameterTypes
    val declaredNullable = if (types == null || part.index == null) null
        else declaresNullableParameter(ClassTypeDef.of(owner), part.name, types, part.index, generationScope.typeLookup())
    return Declaration(if (declaredNullable ?: part.type.isNullable) type.makeNullable() else type, owner.name, variablesOf(owner), variablesOf(member as? GenericDeclaration))
}

private fun variablesOf(declaration: GenericDeclaration?): List<TypeDef.TypeVariable> =
    declaration?.typeParameters.orEmpty().mapNotNull { TypeHierarchy.typeDefOf(it) as? TypeDef.TypeVariable }

/** The generic type of a parameter, or the erased one where the signature leaves parameters out, as the one of a constructor can. */
private fun typeOfParameter(executable: Executable, index: Int): Type =
    executable.genericParameterTypes.takeIf { it.size == executable.parameterCount }?.get(index) ?: executable.parameterTypes[index]

/** The declaration of a part in a type of the sources, or of a library, that the compiler knows: as in a compiled one. */
private fun declared(element: ClassElement, part: SignaturePart, match: Match): Declaration? {
    val types = part.parameterTypes
    val member: MemberElement?
    val type: ClassElement?
    if (types == null) {
        member = element.getEnclosedElements(ElementQuery.ALL_FIELDS.named(part.name)).firstOrNull()
        // A property of Kotlin need not have a field of its own
        type = member?.genericField ?: return Declaration(part.type)
    } else {
        member = methodOf(element, part.name, types, match) ?: return null
        type = if (part.index == null) member.genericReturnType else member.parameters[part.index].genericType
    }
    val ofMethod = variablesOf((member as? MethodElement)?.declaredTypeVariables.orEmpty())
    return if (!namesComparableOfJava(type)) Declaration(TypeDef.of(type), ofMethod)
        else Declaration(TypeDef.of(type), member.declaringType.name, variablesOf(member.declaringType.declaredGenericPlaceholders), ofMethod)
}

private fun methodOf(element: ClassElement, name: String, types: List<TypeDef>, match: Match): MethodElement? {
    val methods: List<MethodElement> = if (name == MethodDef.CONSTRUCTOR) element.getEnclosedElements(ElementQuery.CONSTRUCTORS) else element.getEnclosedElements(ElementQuery.ALL_METHODS.named(name))
    val named = methods.filter { it.parameters.size == types.size }
    return when (match) {
        Match.ERASED -> named.firstOrNull { method -> types.indices.all { takes(TypeDef.erasure(method.parameters[it].type), types[it]) } }
        Match.GENERIC -> named.firstOrNull { method -> types.indices.all { takes(TypeDef.of(method.parameters[it].genericType), types[it]) } }
        Match.NUMBER -> named.singleOrNull()
    }
}

private fun variablesOf(placeholders: List<GenericPlaceholderElement>): List<TypeDef.TypeVariable> =
    placeholders.map { placeholder -> TypeDef.variable(placeholder.variableName, placeholder.bounds.map { TypeDef.of(it) }) }

/** Whether a type of the compiler names a `Comparable<? extends Number>`: any other has the variable of `Comparable` for its argument. */
private fun namesComparableOfJava(type: ClassElement): Boolean = type.typeArguments.values.any { argument ->
    namesComparableOfJava(argument) || type.name == KotlinJavaMappings.JAVA_COMPARABLE && argument is WildcardElement && argument.lowerBounds.isEmpty()
        && argument.upperBounds.any { it.name != "java.lang.Object" || it is GenericPlaceholderElement && it.declaringElement.orElse(null)?.name != KotlinJavaMappings.JAVA_COMPARABLE }
}

/** Whether a parameter is of a type, or of a variable that can stand for it. */
private fun takes(parameter: TypeDef, type: TypeDef): Boolean {
    val declared = TypeHierarchy.unwrap(parameter)
    return ((declared as? TypeDef.Array)?.componentType ?: declared) is TypeDef.TypeVariable || TypeHierarchy.erasedName(declared) == TypeHierarchy.erasedName(type)
}

/**
 * A type with other types for its variables.
 *
 * @param bounded    The variables whose bounds are being written, which a bound that names one of them does not write again
 * @param argumentOf Gives the type for a variable, or `null` for its bound
 */
private fun withArguments(type: TypeName, bounded: Set<String> = emptySet(), argumentOf: (TypeVariableName) -> TypeName?): TypeName = when (type) {
    is TypeVariableName -> argumentOf(type) ?: if (type.name in bounded) STAR else withArguments(type.bounds.first(), bounded + type.name, argumentOf)
    is ParameterizedTypeName -> type.copy(type.isNullable, type.annotations, type.tags, type.typeArguments.map { withArguments(it, bounded, argumentOf) })
    is WildcardTypeName -> {
        val bound = type.inTypes.ifEmpty { type.outTypes }.single().let { if (type == STAR) type else withArguments(it, bounded, argumentOf) }
        if (bound == STAR) STAR else if (type.inTypes.isNotEmpty()) WildcardTypeName.consumerOf(bound) else WildcardTypeName.producerOf(bound)
    }
    else -> type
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
        val arguments = type.typeArguments.map { if (type.rawType == COMPARABLE) argumentOfComparable(it, taken) else withJavaWildcards(it, taken) }
        if (arguments == type.typeArguments) type else type.copy(type.isNullable, type.annotations, type.tags, arguments)
    }
    type !is WildcardTypeName || type == STAR -> type
    type.inTypes.isNotEmpty() -> WildcardTypeName.consumerOf(withJavaWildcards(type.inTypes.single(), taken))
    else -> WildcardTypeName.producerOf(withJavaWildcards(type.outTypes.single(), taken))
}

/** The argument of a `Comparable`, which takes what it is given. */
private fun argumentOfComparable(argument: TypeName, taken: Boolean): TypeName {
    val named = withJavaWildcards(argument, true)
    return when {
        named is WildcardTypeName && named.inTypes.isNotEmpty() -> WildcardTypeName.consumerOf(annotated(named.inTypes.single(), WILDCARD))
        named is WildcardTypeName || !taken -> named
        else -> annotated(named, SUPPRESS_WILDCARDS)
    }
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
    val compared = (type as? ClassTypeDef.Parameterized)?.typeArguments?.single()?.takeIf { it is ClassTypeDef || it is TypeDef.Array }
    return comparable && (compared == null || parameterType == TypeDef.OBJECT || TypeHierarchy.erasedName(parameterType) == TypeHierarchy.erasedName(compared))
}
