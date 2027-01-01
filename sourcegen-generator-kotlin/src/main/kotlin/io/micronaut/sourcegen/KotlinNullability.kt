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

import com.squareup.kotlinpoet.TypeName
import io.micronaut.sourcegen.KotlinFieldRules.isNullified
import io.micronaut.sourcegen.generator.OverrideResolver
import io.micronaut.sourcegen.model.*
import io.micronaut.sourcegen.model.ExpressionDef.*
import io.micronaut.sourcegen.model.ExpressionDef.IfElse
import io.micronaut.sourcegen.model.ExpressionDef.Switch
import io.micronaut.sourcegen.model.StatementDef.*
import java.util.function.Consumer
import org.jspecify.annotations.Nullable

/*
 * The values Kotlin types as nullable where the model does not: the JVM default of a field, a wrapper, `null`
 * and the platform types of Java, and the types the source gives the values.
 */

/**
 * The type arguments of the supertypes that are nullable: the resolved types of the overrides the model declares
 * nullable, or that can return `null`. `get(): String?` overrides the `get` of a `Supplier<String?>` only.
 */
internal fun KotlinWriteContext.nullableArguments(objectDef: ObjectDef?): Set<TypeDef> {
    if (objectDef == null) {
        return emptySet()
    }
    // Asked for by each supertype and each method of the definition
    return nullableArgumentsCache.getOrPut(objectDef) { computeNullableArguments(objectDef) }
}

private fun KotlinWriteContext.computeNullableArguments(objectDef: ObjectDef): Set<TypeDef> {
    val result = LinkedHashSet<TypeDef>()
    for (declared in objectDef.methods) {
        val resolved = OverrideResolver.resolve(objectDef, declared, generationScope, true) ?: continue
        if (!resolved.returnType().isPrimitive && resolved.returnType() != TypeDef.VOID && (declared.returnType.isNullable
                || resolved.returnType() != declared.returnType && returnsPlatformValue(declared))) {
            result.add(resolved.returnType().makeNullable())
        }
        declared.parameters.forEachIndexed { index, parameter ->
            if (parameter.type.isNullable && !resolved.parameterTypes()[index].isPrimitive) {
                result.add(resolved.parameterTypes()[index].makeNullable())
            }
        }
    }
    return result
}

internal fun KotlinWriteContext.withNullableArguments(type: TypeDef, objectDef: ObjectDef): TypeDef {
    val nullable = nullableArguments(objectDef)
    if (nullable.isEmpty() || type !is ClassTypeDef.Parameterized) {
        return type
    }
    return TypeDef.parameterized(type.rawType, *type.typeArguments
        .map { if (nullable.contains(it.makeNullable())) it.makeNullable() else it }.toTypedArray())
}

/**
 * The resolved signature with the nullability the model declares, which the type arguments of the supertype do
 * not carry: `accept(@Nullable Object)` of a `Consumer<String>` takes a `String?`. A narrowed result is nullable
 * too where the body can return `null` - the bytecode's cast lets it through, `as String` throws.
 */
internal fun keepingNullability(method: MethodDef, declared: MethodDef, nullable: Set<TypeDef>): MethodDef {
    if (method === declared) {
        return method
    }
    // A type argument that is nullable is so wherever the supertype names its variable
    val nullableResult = nullable.contains(method.returnType.makeNullable())
    val nullableParameters = method.parameters.map { nullable.contains(it.type.makeNullable()) }
    if (!nullableResult && nullableParameters.none { it }) {
        return method
    }
    val builder = MethodDef.builder(method.name).addModifiers(method.modifiers).addAnnotations(method.annotations)
        .addJavadoc(method.javadoc).synthetic(method.isSynthetic).addThrows(method.throwTypes)
        .returns(if (nullableResult) method.returnType.makeNullable() else method.returnType)
        .addStatements(method.statements).overrides()
    method.typeVariables.forEach { builder.addTypeVariable(it) }
    method.parameters.forEachIndexed { index, parameter ->
        builder.addParameter(ParameterDef.builder(parameter.name,
            if (nullableParameters[index]) parameter.type.makeNullable() else parameter.type)
            .addModifiers(parameter.modifiers).addAnnotations(parameter.annotations).build())
    }
    return builder.build()
}

/** Whether a method returns a value Kotlin cannot tell is not `null`: the result of a call, a field, an element. */
private fun returnsPlatformValue(method: MethodDef): Boolean {
    fun platform(expression: ExpressionDef?): Boolean = when (val value = expression?.let { unwrapCasts(it) }) {
        null -> false
        is Constant -> value.value == null
        // The erased result of a compiled Java method, which the narrowed return casts
        is InvokeInstanceMethod -> !value.method.isConstructor && value.type() == TypeDef.OBJECT
            && value.instance !is VariableDef.This && value.instance !is VariableDef.Super
            && loadedClass(value.instance.type())?.let { !it.isAnnotationPresent(Metadata::class.java) } == true
        is IfElse -> platform(value.ifExpression) || platform(value.elseExpression)
        else -> false
    }
    fun returns(statement: StatementDef?): Boolean = when (statement) {
        null -> false
        is Return -> platform(statement.expression)
        is StatementDef.Multi -> statement.statements.any { returns(it) }
        is StatementDef.If -> returns(statement.statement)
        is StatementDef.IfElse -> returns(statement.statement) || returns(statement.elseStatement)
        is StatementDef.While -> returns(statement.statement)
        is StatementDef.Synchronized -> returns(statement.statement)
        is StatementDef.Switch -> statement.cases.values.any { returns(it) } || returns(statement.defaultCase)
        is StatementDef.Try -> returns(statement.statement) || returns(statement.finallyStatement)
            || statement.catches.any { returns(it.statement) }
        else -> false
    }
    return method.statements.any { returns(it) }
}

/**
 * Whether a type is a wrapper of a primitive the model types as not null. Kotlin types a wrapper as its
 * primitive, whose JVM type is the primitive's; the parameter, the result and the local of one are written
 * nullable, which is the wrapper in the JVM and holds `null` as Java's does.
 */
internal fun isBoxed(type: TypeDef): Boolean = !type.isNullable && KotlinConversions.unboxed(type) != null

/**
 * Whether the parameters and the result of a function are written as the model declares them, a wrapper
 * nullable: an override takes the types of the method it overrides.
 */
internal fun declaresOwnSignature(method: MethodDef): Boolean = !method.isOverride

/**
 * Whether a function returns a value Kotlin types as nullable where the model types its result as not null:
 * `null`, a field holding the JVM default, a local assigned `null`, a nullable result of a Java method such as
 * the message of an exception. Its result is nullable, as the one of the JVM is.
 */
internal fun KotlinWriteContext.returnsNullable(objectDef: ObjectDef?, method: MethodDef): Boolean {
    if (method.isConstructor || method.isOverride || method.returnType.isPrimitive || method.returnType.isNullable
        || method.returnType == TypeDef.VOID || overridesClone(objectDef, method)) {
        return false
    }
    nullableReturnsCache[method]?.let { return it }
    // A method returning its own result is not nullable for that
    nullableReturnsCache[method] = false
    var nullable = isBoxed(method.returnType)
    if (!nullable) {
        val variables = if (takesNullableVariables(method.returnType)) nullableVariables(method, objectDef) else null
        ownReturns(Multi(method.statements), emptySet()) { returned, notNull ->
            val expression = returned.expression
            if (!nullable && expression != null
                && (isMaybeNull(objectDef, method, expression) || variables?.has(expression, notNull) == true)) {
                nullable = true
            }
        }
    }
    nullableReturnsCache[method] = nullable
    return nullable
}

/**
 * Whether Kotlin takes a value of a type variable as one that can be null: of a variable without a bound, or whose bounds are
 * nullable. One that is not declared where it is used is written as its bound.
 *
 * @param functions The functions that can declare it, the innermost first
 */
internal fun isNullableVariable(type: TypeDef, functions: List<MethodDef>, objectDef: ObjectDef?): Boolean =
    isNullableVariable(type, functions.map { it.typeVariables } + listOf(objectDef?.let { TypeOperations.typeVariablesOf(it) }.orEmpty()))

/** The same of the variables each scope declares, the innermost first: a bound names one of the scope it is declared in, or of one around it. */
private fun isNullableVariable(type: TypeDef, scopes: List<List<TypeDef.TypeVariable>>): Boolean {
    val name = (TypeHierarchy.unwrap(type) as? TypeDef.TypeVariable)?.name ?: return false
    val around = scopes.dropWhile { variables -> variables.none { it.name == name } }
    val (named, others) = around.firstOrNull()?.partition { it.name == name } ?: return false
    return named.first().bounds.all { it.isNullable || isNullableVariable(it, listOf(others) + around.drop(1)) }
}

/** The name of the type a value is cast to where null is taken: the nullable one, but for a variable that can be null, which every type names as it is. */
internal fun takingNull(type: TypeDef, name: TypeName, functions: List<MethodDef>, objectDef: ObjectDef?): TypeName =
    if (isNullableVariable(type, functions, objectDef)) name else name.copy(nullable = true)

/** The functions whose type variables a function can name: its own, and for a lambda those of the functions it is written in. */
internal fun KotlinWriteContext.functionsAround(methodDef: MethodDef?, objectDef: ObjectDef?): List<MethodDef> = when {
    methodDef == null -> emptyList()
    objectDef != null && objectDef.methods.any { it === methodDef } -> listOf(methodDef)
    else -> enclosingFunctions.dropWhile { it !== methodDef }.ifEmpty { listOf(methodDef) + enclosingFunctions }
}

/**
 * The values of type variables that Kotlin takes as ones that can be null, and the locals of other types that hold them.
 *
 * @param functions The functions whose statements have the values, the innermost first
 * @param objectDef The definition
 * @param locals    The locals that hold them
 * @param assigned  The locals a function assigns after they are declared, which can be null again after a condition
 */
internal class NullableVariables(
    private val functions: List<MethodDef>,
    private val objectDef: ObjectDef?,
    private val locals: Set<String>,
    private val assigned: (MethodDef) -> Set<String>
) {
    /**
     * Whether a value is one, or a result of a conditional or a switch.
     *
     * @param notNull The variables that conditions tell are not null where the value is written
     */
    fun has(value: ExpressionDef, notNull: Set<String>): Boolean =
        resultsInNullable(operandOf(value), { it in notNull }, { name -> functions.any { name in assigned(it) } }, ::operandOf) {
            it is VariableDef.Local && it.name in locals || isNullableVariable(it.type(), functions, objectDef)
        }

    /** A cast to an Object is not written where null is taken. */
    private fun operandOf(value: ExpressionDef): ExpressionDef =
        if (value is Cast && value.type == TypeDef.OBJECT) unwrapCasts(value) else withoutUnwrittenCasts(value)
}

/** The values in the statements of a function. */
internal fun KotlinWriteContext.nullableVariables(method: MethodDef, objectDef: ObjectDef?): NullableVariables =
    NullableVariables(functionsAround(method, objectDef), objectDef, variableLocals(method, objectDef), ::assignedLocals)

/** The locals of a function, and those it captures, that hold a value of a type variable that can be null, or another such local. */
private fun KotlinWriteContext.variableLocals(method: MethodDef, objectDef: ObjectDef?): Set<String> {
    val functions = functionsAround(method, objectDef)
    // Those of a lambda are kept with the ones of the function it is written in, which has those it captures itself
    val captured = functions.getOrNull(1)?.let { variableLocals(it, objectDef) }.orEmpty()
    return variableLocalsCache[method] ?: keepVariableLocals(functions, objectDef, captured, emptySet())
}

/** Keeps them for a function and the lambdas in it. */
private fun KotlinWriteContext.keepVariableLocals(functions: List<MethodDef>, objectDef: ObjectDef?, captured: Set<String>, notNull: Set<String>): Set<String> {
    // A lambda that is written in several places holds what it does in any of them
    val locals = computeVariableLocals(functions, objectDef, captured, notNull, ::assignedLocals) + variableLocalsCache[functions.first()].orEmpty()
    variableLocalsCache[functions.first()] = locals
    forEachStatement(Multi(functions.first().statements), notNull, { lambda, known -> keepVariableLocals(listOf(lambda) + functions, objectDef, locals, known) }) { _, _ -> }
    return locals
}

/**
 * The same, where no rendering keeps them.
 *
 * @param functions The function, and those it is written in
 * @param captured  The ones of the functions it is written in
 * @param notNull   The variables that conditions tell are not null where the function is written
 */
internal fun computeVariableLocals(
    functions: List<MethodDef>,
    objectDef: ObjectDef?,
    captured: Set<String>,
    notNull: Set<String>,
    assigned: (MethodDef) -> Set<String>
): Set<String> {
    val body = Multi(functions.first().statements)
    val locals = HashSet(captured)
    // A parameter of the function hides the one it is named as. A local does from where it is declared, so that the name can stand for both
    functions.first().parameters.forEach { locals.remove(it.name) }
    val variables = NullableVariables(functions, objectDef, locals, assigned)
    do {
        val found = locals.size
        forEachStatement(body, notNull, { _, _ -> }) { statement, known ->
            val (local, value) = when (statement) {
                is DefineAndAssign -> statement.variable to statement.expression
                is Assign -> statement.variable to statement.expression
                else -> return@forEachStatement
            }
            if (takesNullableVariables(local.type()) && variables.has(value, known)) {
                locals.add(local.name)
            }
        }
        // A local can hold one that is assigned further down in a loop
    } while (locals.size > found)
    return locals
}

/**
 * Whether a value, or a result of a conditional or a switch, is of a nullable type, where no condition tells that it is not null.
 *
 * @param operandOf What is written of a value
 */
private fun resultsInNullable(
    value: ExpressionDef,
    isNotNull: (String) -> Boolean,
    isAssigned: (String) -> Boolean,
    operandOf: (ExpressionDef) -> ExpressionDef,
    isNullable: (ExpressionDef) -> Boolean
): Boolean = when (value) {
    is IfElse -> listOf(true to value.ifExpression, false to value.elseExpression).any { (outcome, result) ->
        val known = notNullWhen(value.condition, outcome)
        !isCastNotNull(result, value.type) && resultsInNullable(operandOf(result), { it in known || isNotNull(it) }, isAssigned, operandOf, isNullable)
    }
    is Switch -> resultsOf(value).any { !isCastNotNull(it, value.type) && resultsInNullable(operandOf(it), isNotNull, isAssigned, operandOf, isNullable) }
    is SwitchYieldCase -> buildList { ownReturns(value.statement, emptySet()) { returned, known -> returned.expression?.let { add(it to known) } } }
        .any { (result, known) -> !isCastNotNull(result, value.type) && resultsInNullable(operandOf(result), { it in known || isNotNull(it) }, isAssigned, operandOf, isNullable) }
    else -> isNullable(value) && stableName(value)?.let { isNotNull(it) && !isAssigned(it) } != true
}

/** Whether a result is cast or converted to the type of its conditional or switch, which throws for null but where the result is typed nullable. */
private fun isCastNotNull(result: ExpressionDef, type: TypeDef): Boolean = isWrittenAsItsType(result, type) && !result.type().isNullable

/** Whether what holds a value of a type variable is declared nullable for it: what is of another type the model types as not null. */
internal fun takesNullableVariables(type: TypeDef): Boolean = !type.isNullable && !type.isPrimitive && TypeHierarchy.unwrap(type) !is TypeDef.TypeVariable

/** Whether Kotlin types a value as nullable where it is written: by its type or the one of a result, where no condition tells that it is not null. */
internal fun KotlinWriteContext.isKotlinNullable(value: ExpressionDef, objectDef: ObjectDef?, methodDef: MethodDef, scope: KotlinRenderScope): Boolean {
    if (isPrimitiveType(value.type()) || isNullLiteral(value) || isKnownNotNull(value, scope)) {
        return false
    }
    val functions = functionsAround(methodDef, objectDef)
    return value.type().isNullable || resultsInNullable(withoutUnwrittenCasts(value), scope::isNotNull, { name -> functions.any { name in assignedLocals(it) } }, ::withoutUnwrittenCasts) {
        isNullableVariable(it.type(), functions, objectDef)
    }
}

/**
 * Whether a local of a function is written nullable: one the model assigns `null` or a value of a type variable that can be null, and
 * one of a wrapper.
 */
internal fun KotlinWriteContext.isNullableLocal(local: VariableDef.Local, method: MethodDef, objectDef: ObjectDef?): Boolean =
    local.name in nullableLocals(method) || takesNullableVariables(local.type) && local.name in variableLocals(method, objectDef)

private fun KotlinWriteContext.nullableLocals(method: MethodDef): Set<String> = nullableLocalsCache.getOrPut(method) { computeNullableLocals(method) }

/** The locals the statements of a function assign after they are declared, those of its lambdas and cases among them. */
internal fun KotlinWriteContext.assignedLocals(method: MethodDef): Set<String> = assignedLocalsCache.getOrPut(method) { computeAssignedLocals(method) }

/** The same, where no rendering keeps them. */
internal fun computeAssignedLocals(method: MethodDef): Set<String> = buildSet {
    forEachStatement(Multi(method.statements)) { statement ->
        if (statement is Assign) {
            add(statement.variable.name)
        }
    }
}

private fun computeNullableLocals(method: MethodDef): Set<String> {
    val result = LinkedHashSet<String>()
    forEachStatement(Multi(method.statements)) { statement ->
        when (statement) {
            is DefineAndAssign -> if (declaresNullableLocal(statement)) {
                result.add(statement.variable.name)
            }
            is Assign -> if (holdsNullLiteral(statement.expression)) {
                result.add(statement.variable.name)
            }
            else -> Unit
        }
    }
    return result
}

/** Whether a local declared not null is assigned `null` or is a wrapper. */
private fun declaresNullableLocal(statement: DefineAndAssign): Boolean =
    !statement.variable.type.isNullable && !statement.variable.type.isPrimitive
        && (holdsNullLiteral(statement.expression) || isBoxed(statement.variable.type))

/** Whether a value is `null`, or a conditional or a switch expression one of whose values is. */
private fun holdsNullLiteral(expression: ExpressionDef): Boolean = when (val value = unwrapCasts(expression)) {
    is IfElse -> holdsNullLiteral(value.ifExpression) || holdsNullLiteral(value.elseExpression)
    is Switch -> value.cases.values.any { holdsNullLiteral(it) } || value.defaultCase?.let { holdsNullLiteral(it) } == true
    else -> isNullLiteral(value)
}

/**
 * Whether a value is one Kotlin types as nullable where the model types it as not null: rendered with `!!`
 * where Kotlin needs a value, as it is where it takes `null`.
 */
internal fun KotlinWriteContext.isMaybeNull(objectDef: ObjectDef?, method: MethodDef?, expression: ExpressionDef, scope: KotlinRenderScope? = null): Boolean {
    if (isPrimitiveType(expression.type())) {
        return false
    }
    var value = expression
    // A cast the source does not write keeps the value as it is
    while (value is Cast && (value.type == value.expressionDef.type() || value.type == TypeDef.OBJECT)) {
        value = value.expressionDef
    }
    return when (value) {
        is Constant -> value.value == null
        is VariableDef.Field -> {
            val owner = if (value.declaringType == TypeDef.THIS) objectDef
                else generationScope.definitionOf(TypeHierarchy.unwrap(value.declaringType) as? ClassTypeDef, objectDef)
            owner != null && value.name in nullifiedFields(owner)
        }
        is VariableDef.StaticField -> generationScope.definitionOf(value.ownerType, objectDef)
            ?.let { value.name in nullifiedFields(it) } == true
        is VariableDef.Local -> scope?.isNullableLocal(value.name) ?: (method != null && isNullableLocal(value, method, objectDef))
        is VariableDef.MethodParameter -> isBoxedParameter(method, value.name, scope)
        is InvokeInstanceMethod -> !value.method.isConstructor && (isNullableJavaResult(value, objectDef, method)
            || generatedReturnsNullable(ownerOf(objectDef, value.instance.type()), objectDef, value.method))
        is InvokeStaticMethod -> generatedReturnsNullable(value.classDef, objectDef, value.method)
        is IfElse -> isMaybeNull(objectDef, method, value.ifExpression, scope) || isMaybeNull(objectDef, method, value.elseExpression, scope)
        is Switch -> value.cases.values.any { isMaybeNull(objectDef, method, it, scope) }
            || value.defaultCase?.let { isMaybeNull(objectDef, method, it, scope) } == true
        is SwitchYieldCase -> yieldedBy(value).any { isMaybeNull(objectDef, method, it, scope) }
        else -> false
    }
}

/** Whether a value can be null, by its type or the one of a result, or though Kotlin does not know of it. */
internal fun KotlinWriteContext.canBeNull(value: ExpressionDef, methodDef: MethodDef, objectDef: ObjectDef?, scope: KotlinRenderScope): Boolean =
    !isPrimitiveType(value.type()) && (canBeNullLiteral(value) || isMaybeNull(objectDef, methodDef, value, scope)
        || anyResult(value) { it.type().isNullable || isOfPlatformType(withoutUnwrittenCasts(it), objectDef)
            || it is Cast && !isPrimitiveType(it.type) && canBeNull(it.expressionDef, methodDef, objectDef, scope) })

/**
 * Whether a value can be null though Kotlin does not type it as nullable: a result or a field of a compiled class, and an
 * element of an array.
 */
internal fun KotlinWriteContext.isOfPlatformType(value: ExpressionDef, objectDef: ObjectDef?): Boolean = !isPrimitiveType(value.type()) && when (value) {
    is InvokeInstanceMethod -> !value.method.isConstructor && generationScope.definitionOf(ownerOf(objectDef, value.instance.type()), objectDef) == null
    is InvokeStaticMethod -> generationScope.definitionOf(value.classDef, objectDef) == null
    is VariableDef.Field -> value.declaringType != TypeDef.THIS
        && generationScope.definitionOf(TypeHierarchy.unwrap(value.declaringType) as? ClassTypeDef, objectDef) == null
    is VariableDef.StaticField -> generationScope.definitionOf(value.ownerType, objectDef) == null
    is ArrayElement -> true
    else -> false
}

/** Whether a parameter is one of a wrapper that its function declares nullable. */
internal fun KotlinWriteContext.isBoxedParameter(method: MethodDef?, name: String, scope: KotlinRenderScope?): Boolean {
    val owner = scope?.parameterOwner(name) ?: method ?: return false
    // A lambda's parameter is the one of the functional interface
    if (scope != null && !owner.isConstructor && enclosingFunctions.none { it === owner }) {
        return false
    }
    val parameter = owner.parameters.firstOrNull { it.name == name } ?: return false
    return declaresOwnSignature(owner) && isBoxed(parameter.type)
}

/** Whether a generated method returns a value Kotlin types as nullable where the model does not. */
internal fun KotlinWriteContext.generatedReturnsNullable(owner: ClassTypeDef?, objectDef: ObjectDef?, callMethod: MethodDef): Boolean {
    val definition = generationScope.definitionOf(owner, objectDef) ?: return false
    val declared = declaredCallee(definition, callMethod.name, callMethod.parameters.map { it.type }) ?: return false
    return returnsNullable(definition, declared)
}

/** The method of a generated definition a call invokes, `<init>` for a constructor. */
internal fun declaredCallee(definition: ObjectDef, name: String, parameterTypes: List<TypeDef>): MethodDef? {
    val named = definition.methods.filter { declared ->
        (if (name == MethodDef.CONSTRUCTOR) declared.isConstructor else declared.name == name) && declared.parameters.size == parameterTypes.size
    }
    return named.firstOrNull { declared -> declared.parameters.map { it.type } == parameterTypes } ?: named.firstOrNull { declared ->
        // A variable the call names without its bounds has those the method declares
        fun erased(types: List<TypeDef>) = types.map { type ->
            TypeHierarchy.erasedName(TypeOperations.erase(type, declared.typeVariables, TypeOperations.typeVariablesOf(definition)), definition)
        }
        erased(declared.parameters.map { it.type }) == erased(parameterTypes)
    }
}

/**
 * Whether the parameter an argument is passed to takes `null` in Kotlin: one declared nullable, one of a
 * compiled Java method, whose type is a platform one, and one of a wrapper a generated function declares.
 */
internal fun KotlinWriteContext.takesNull(owner: ClassTypeDef?, objectDef: ObjectDef?, name: String?, parameterTypes: List<TypeDef>, index: Int): Boolean {
    val parameterType = parameterTypes[index]
    if (parameterType.isPrimitive) {
        return false
    }
    if (parameterType.isNullable) {
        return true
    }
    val definition = generationScope.definitionOf(owner, objectDef)
    if (definition != null) {
        val declared = name?.let { declaredCallee(definition, it, parameterTypes) } ?: return false
        val declaredType = declared.parameters[index].type
        return declaredType.isNullable || declaresOwnSignature(declared) && isBoxed(declaredType)
    }
    return owner != null && loadedClass(owner, generationScope.typeLookup()) != null && !isKotlinClass(owner, generationScope.typeLookup())
}

/** Whether a call is of a Java method whose result Kotlin types as nullable: the message of an exception. */
internal fun KotlinWriteContext.isNullableJavaResult(call: InvokeInstanceMethod, objectDef: ObjectDef?, method: MethodDef?): Boolean {
    if (!KotlinJavaMappings.mayBeNullableProperty(call.method)) {
        return false
    }
    val receiver = if (method != null) sourceTypeOf(call.instance, method, objectDef) else call.instance.type()
    return KotlinJavaMappings.isNullableProperty(loadedClass(receiver, generationScope.typeLookup()), call.method)
}

internal fun KotlinWriteContext.nullifiedFields(objectDef: ObjectDef): Set<String> {
    fun compute(): Set<String> {
        val fields = when (objectDef) {
            is ClassDef -> objectDef.fields
            is EnumDef -> objectDef.fields
            else -> emptyList()
        }
        // The properties of a definition declaring its constructors are written as its fields are
        val properties = if (objectDef !is RecordDef && objectDef.methods.any { it.isConstructor }) {
            objectDef.properties.map { FieldDef.builder(it.name).ofType(it.type).addModifiers(it.modifiers).build() }
        } else {
            emptyList()
        }
        return (fields + properties).filter { isNullified(objectDef, it, variableFields(objectDef)) }.map { it.name }.toSet()
    }
    return nullifiedFieldsCache.getOrPut(objectDef) { compute() }
}

/** The names of the fields of a definition that hold a value of a type variable that can be null. */
internal fun KotlinWriteContext.variableFields(objectDef: ObjectDef?): Set<String> =
    if (objectDef == null) emptySet() else variableFieldsCache.getOrPut(objectDef) { KotlinFieldRules.fieldsOfNullableVariables(objectDef) }

/** Whether a compiled class is a Kotlin one, whose parameters are not the platform types a Java one has. */
internal fun isKotlinClass(owner: ClassTypeDef?, lookup: TypeLookup = TypeLookup.reflective()): Boolean {
    val name = owner?.name ?: return false
    return try {
        lookup.loadClass(name)?.isAnnotationPresent(Metadata::class.java) == true
    } catch (e: LinkageError) {
        false
    }
}

/**
 * Whether a parameter of a compiled Kotlin function or constructor is declared nullable, or `null` where that is not known. The
 * metadata is read by kotlin-reflect where the processor has it, which is looked up by name: it is no dependency of the
 * generator. Whether one of a type variable is null depends on what it is inferred of. A method it inherits of a Java class
 * says so by its annotations.
 */
internal fun declaresNullableParameter(owner: ClassTypeDef?, methodName: String?, parameterTypes: List<TypeDef>, index: Int,
                                       lookup: TypeLookup = TypeLookup.reflective()): Boolean? {
    val name = owner?.name ?: return null
    val type = lookup.loadClass(name) ?: return null
    return try {
        val erased = erasedNames(parameterTypes)
        val named = executablesOf(type, methodName).filter { it.parameterCount == erased.size }
        // The overload of the signature, or each where the signature is of none
        val candidates = named.filter { method -> method.parameterTypes.map { it.typeName } == erased }.ifEmpty { named }
        val nullable = candidates.map { method ->
            if (method.declaringClass.isAnnotationPresent(Metadata::class.java)) declaresNullableParameter(method, index) else annotationsAllowNull(method, index)
        }.distinct()
        // Not nullable where one of several is not
        if (false in nullable) false else nullable.singleOrNull()
    } catch (e: Throwable) {
        null
    }
}

@Suppress("NO_REFLECTION_IN_CLASS_PATH")
private fun declaresNullableParameter(method: java.lang.reflect.Executable, index: Int): Boolean? {
    // kotlin-reflect reads the metadata, where it is there to: only its interfaces are in the stdlib
    val function = Class.forName("kotlin.reflect.jvm.ReflectJvmMapping")
        .getMethod("getKotlinFunction", method.javaClass)
        .invoke(null, method) as? kotlin.reflect.KFunction<*>
    val parameters = function?.parameters?.filter { it.kind == kotlin.reflect.KParameter.Kind.VALUE }
    val type = parameters?.takeIf { it.size == method.parameterCount }?.get(index)?.type ?: return null
    val bounds = (type.classifier as? kotlin.reflect.KTypeParameter)?.upperBounds
    return if (type.isMarkedNullable) true else if (bounds != null && bounds.all { it.isMarkedNullable }) null else false
}

/**
 * The type a value has in the source: that of the parameter it names, which an override can have narrowed
 * from the type the model built the value with. A cast to the type the value already has is not written.
 */
internal fun KotlinWriteContext.sourceTypeOf(value: ExpressionDef, methodDef: MethodDef, objectDef: ObjectDef?): TypeDef {
    if (value is Cast) {
        return if (value.type == value.expressionDef.type()) {
            sourceTypeOf(value.expressionDef, methodDef, objectDef)
        } else {
            value.type
        }
    }
    if (value is InvokeInstanceMethod && !value.method.isConstructor) {
        // The result of a generated method that override resolution narrowed has the narrowed type
        OverrideResolver.emittedSignature(
            ownerOf(objectDef, value.instance.type()), objectDef, methodDef, value.method, generationScope, true
        )?.let { return it.returnType }
    }
    if (value is IfElse) {
        return branchesType(listOf(value.ifExpression, value.elseExpression), value.type(), methodDef, objectDef)
    }
    if (value is Switch) {
        return branchesType(value.cases.values + listOfNotNull(value.defaultCase), value.type(), methodDef, objectDef)
    }
    if (value is ArrayElement) {
        narrowedElementType(value, methodDef, objectDef)?.let { return it }
    }
    if (value is VariableDef.MethodParameter) {
        parameterSourceType(value, methodDef)?.let { return it }
    }
    if (value is Constant) {
        return literalTypeOf(value)
    }
    return value.type()
}

/** The type of an element of an array an override narrowed: the narrowed component type, `null` for another. */
private fun KotlinWriteContext.narrowedElementType(value: ArrayElement, methodDef: MethodDef, objectDef: ObjectDef?): TypeDef? {
    val arrayType = sourceTypeOf(value.expression, methodDef, objectDef)
    if (arrayType != value.expression.type() && arrayType is TypeDef.Array) {
        return if (arrayType.dimensions == 1) {
            arrayType.componentType
        } else {
            TypeDef.array(arrayType.componentType, arrayType.dimensions - 1)
        }
    }
    return null
}

/** The type of the parameter a value names: of the function, or of one a lambda captures it from, as it is written. */
private fun KotlinWriteContext.parameterSourceType(value: VariableDef.MethodParameter, methodDef: MethodDef): TypeDef? {
    methodDef.parameters.firstOrNull { it.name == value.name }?.let { return it.type }
    // A lambda captures the parameter of the function it is written in, as that function is written
    enclosingFunctions.forEach { outer ->
        outer.parameters.firstOrNull { it.name == value.name }?.let { return it.type }
    }
    return null
}

/**
 * The type of a conditional or a switch expression: the type its results have, where they agree. Where they
 * do not, Kotlin types the expression by what they have in common, which need not be the type of the model;
 * one that differs from it is returned, which says that the source type differs. One with a `null` result
 * keeps its type: `null` cannot be cast to a non-null type.
 */
private fun KotlinWriteContext.branchesType(
    results: Collection<ExpressionDef>,
    modelType: TypeDef,
    methodDef: MethodDef,
    objectDef: ObjectDef?
): TypeDef {
    if (results.any { it is Constant && it.value == null }) {
        return modelType
    }
    val types = results.map {
        if (castsBranch(it, modelType) || isTypedResult(it, modelType, methodDef, objectDef)) modelType else sourceTypeOf(it, methodDef, objectDef)
    }.distinct()
    if (results.any { isTypedResult(it, modelType, methodDef, objectDef) } || retypesIntegerLiterals(results, modelType, methodDef, objectDef)) {
        // What it has in common with the others is the type of the model, or an Object the model casts implicitly
        return if (TypeDef.OBJECT in types) TypeDef.OBJECT else modelType
    }
    return types.singleOrNull() ?: types.firstOrNull { it != modelType } ?: modelType
}

/**
 * The type Kotlin gives a value a member is called on. A conditional or a switch whose results are of several types is of
 * what they have in common, which the type of the model stands for: the `if (flag) number else 5` of a `Number` is no int,
 * whose `intValue()` is the value itself. A `null` result tells no type.
 */
internal fun KotlinWriteContext.receiverTypeOf(value: ExpressionDef, methodDef: MethodDef, objectDef: ObjectDef?): TypeDef {
    val conditional = withoutUnwrittenCasts(value)
    val types = resultTypes(conditional, methodDef, objectDef)
    if (types.isEmpty()) {
        return sourceTypeOf(value, methodDef, objectDef)
    }
    return types.singleOrNull() ?: conditional.type()
}

/** The different types the results of a conditional or a switch are written as, without `null`: none of another value. */
internal fun KotlinWriteContext.resultTypes(conditional: ExpressionDef, methodDef: MethodDef, objectDef: ObjectDef?): List<TypeDef> {
    val results = resultsOf(conditional).filterNot { isNullLiteral(it) }
    val type = conditional.type()
    if (results.isNotEmpty() && primitiveOf(type) != null) {
        // Its results are converted
        return listOf(type)
    }
    // Kotlin has one type for a primitive and its box
    return results.map {
        val cast = castsBranch(it, type) || conditional is SwitchYieldCase && yieldsFromLambda(conditional) && requiresImplicitReturnCast(type, it.type())
        // Written converted: the int of a `Long` switch is a long
        if (cast || isTypedResult(it, type, methodDef, objectDef)) type else receiverTypeOf(KotlinConversions.coerce(it, type), methodDef, objectDef)
    }.distinctBy { primitiveOf(it) ?: TypeHierarchy.unwrap(it) }
}

/** The results of a conditional or a switch expression, or of a case that yields; none of another value. */
internal fun resultsOf(value: ExpressionDef): List<ExpressionDef> = when (value) {
    is IfElse -> listOf(value.ifExpression, value.elseExpression)
    is Switch -> value.cases.values + listOfNotNull(value.defaultCase)
    is SwitchYieldCase -> yieldedBy(value)
    else -> emptyList()
}

/** Whether a value is a conditional or a switch that results in `null`, also in a nested one. */
internal fun resultsInNull(value: ExpressionDef): Boolean = withoutUnwrittenCasts(value).let { conditional ->
    !isPrimitiveType(conditional.type()) && resultsOf(conditional).any(::canBeNullLiteral)
}

/** Whether the receiver of a method reference can be null, by its type or by one of its results. */
internal fun isNullableReceiver(instance: ExpressionDef): Boolean = instance.type().isNullable || resultsInNull(instance)

/** Whether Kotlin knows that a value is not null where it is written: a parameter or a local that is assigned once, by a condition. */
internal fun KotlinWriteContext.isKnownNotNull(value: ExpressionDef, scope: KotlinRenderScope): Boolean {
    val name = stableName(value) ?: return false
    return scope.isNotNull(name) && enclosingFunctions.none { name in assignedLocals(it) }
}

/** The parameters and locals that are not null where a condition has the outcome. The casts of one, and of what it checks, are not written. */
internal fun notNullWhen(condition: ExpressionDef, outcome: Boolean): Set<String> = when (condition) {
    is Cast -> notNullWhen(condition.expressionDef, outcome)
    is IsNull -> if (outcome) emptySet() else setOfNotNull(stableName(unwrapCasts(condition.expression)))
    is IsNotNull -> if (outcome) setOfNotNull(stableName(unwrapCasts(condition.expression))) else emptySet()
    is And -> if (outcome) notNullWhen(condition.left, true) + notNullWhen(condition.right, true) else emptySet()
    is Or -> if (outcome) emptySet() else notNullWhen(condition.left, false) + notNullWhen(condition.right, false)
    is IsTrue -> notNullWhen(condition.expression, outcome)
    is IsFalse -> notNullWhen(condition.expression, !outcome)
    else -> emptySet()
}

/** The parameters and locals that are not null after a statement, as it does not complete where they are. */
internal fun notNullAfter(statement: StatementDef): Set<String> = when (statement) {
    is StatementDef.If -> if (Completion.KOTLIN.cannotCompleteNormally(statement.statement)) notNullWhen(statement.condition, false) else emptySet()
    is StatementDef.IfElse -> when {
        Completion.KOTLIN.cannotCompleteNormally(statement.statement) -> notNullWhen(statement.condition, false)
        Completion.KOTLIN.cannotCompleteNormally(statement.elseStatement) -> notNullWhen(statement.condition, true)
        else -> emptySet()
    }
    else -> emptySet()
}

/** Whether evaluating an argument has no effect and does not fail, nor may a cast to the type of the parameter. */
internal fun isInertArgument(call: InvokeInstanceMethod, index: Int): Boolean {
    val value = call.values[index]
    val type = value.type()
    val parameter = call.method.parameters.getOrNull(index)?.type
    val isCast = parameter != null && parameter != TypeDef.OBJECT
        && (type == TypeDef.OBJECT || type is TypeDef.TypeVariable || type is TypeDef.Array && type != parameter || narrowsSupertypeConstant(parameter, value)
        // The method of a Number, which a class of its own overrides
        || parameter.isPrimitive && primitiveOf(type) == null)
    return isInert(value) && (!isCast || isNullLiteral(value))
}

/** Whether evaluating a value has no effect and does not fail, but for a `null`: nothing tells when it is evaluated. */
internal fun isInert(value: ExpressionDef): Boolean = when (value) {
    is Constant, is VariableDef.This, is VariableDef.Super, is VariableDef.Local, is VariableDef.MethodParameter, is Lambda -> true
    // An instance of another type is cast to the one that declares the field
    is VariableDef.Field -> isInert(value.instance) && (value.instance is VariableDef.This || value.instance.type() == value.declaringType)
    // A cast of a primitive converts it, or boxes it where the type is one of its box
    is Cast -> isInert(value.expressionDef) && (value.type == TypeDef.OBJECT || isPrimitiveType(value.expressionDef.type()) && !castCanFail(value))
    else -> false
}

/** Whether a value is `null`, or a conditional or a switch one of whose results is, also of a nested one. */
internal fun canBeNullLiteral(value: ExpressionDef): Boolean =
    isNullLiteral(value) || resultsOf(withoutUnwrittenCasts(value)).any(::canBeNullLiteral)

/** A value without the casts that are not written: to the type it already has, also below casts the last one stands for. */
internal fun withoutUnwrittenCasts(value: ExpressionDef): ExpressionDef {
    var operand = value
    while (operand is Cast) {
        val cast = collapseNestedCasts(operand.expressionDef, operand.type)
        if (operand.type != cast.type()) {
            break
        }
        operand = cast
    }
    return operand
}

/**
 * Whether Kotlin gives an integer literal among the results of a conditional or a switch the type of another result: where
 * no type is expected, the 5 of `if (flag) 5 else 6L` is a Long, as it is a Byte or a Short beside one. The results of a
 * primitive or a box are converted to it.
 *
 * @param results The results
 * @param type    The type of the conditional or the switch
 * @param scope   The scope that knows the variables Kotlin smart casts, to a type that is not known here
 */
internal fun KotlinWriteContext.retypesIntegerLiterals(
    results: Collection<ExpressionDef>,
    type: TypeDef,
    methodDef: MethodDef,
    objectDef: ObjectDef?,
    scope: KotlinRenderScope? = null
): Boolean = primitiveOf(type) == null && results.any { isIntegerLiteral(it) }
    && results.any { retypesIntegerLiterals(it, methodDef, objectDef, scope) }

/** Whether Kotlin gives an integer literal beside a value its type: a long, a byte or a short, or a value smart cast to an unknown one. */
internal fun KotlinWriteContext.retypesIntegerLiterals(
    result: ExpressionDef,
    methodDef: MethodDef,
    objectDef: ObjectDef?,
    scope: KotlinRenderScope?
): Boolean {
    val conditional = withoutUnwrittenCasts(result)
    val results = resultsOf(conditional)
    val type = primitiveOf(if (results.isEmpty()) sourceTypeOf(conditional, methodDef, objectDef) else conditional.type())
    return if (type != null) {
        type == TypeDef.Primitive.LONG || type == TypeDef.Primitive.BYTE || type == TypeDef.Primitive.SHORT
    } else {
        results.any { retypesIntegerLiterals(it, methodDef, objectDef, scope) }
            || smartCastKey(conditional)?.let { scope?.isSmartCast(it) } == true
    }
}

/**
 * Whether a literal among the results of a value is cast to the type of the conditional or the switch it is a result of, also
 * in a nested one: a constant typed as a supertype of its value, or an integer beside a number Kotlin would type it as.
 */
internal fun KotlinWriteContext.resultsInTypedLiteral(
    value: ExpressionDef,
    methodDef: MethodDef,
    objectDef: ObjectDef?,
    scope: KotlinRenderScope? = null
): Boolean {
    val conditional = withoutUnwrittenCasts(value)
    val results = resultsOf(conditional)
    return isSupertypeConstant(value) || retypesIntegerLiterals(results, conditional.type(), methodDef, objectDef, scope)
        || results.any { resultsInTypedLiteral(it, methodDef, objectDef, scope) }
}

/**
 * Whether a value is written as an integer literal, which has no type of its own in Kotlin: the constant of an int, an
 * operation on such constants, or a conditional or a switch that results in them, or in `null`.
 */
internal fun isIntegerLiteral(value: ExpressionDef): Boolean = when (value) {
    is Constant -> value.value != null && primitiveOf(value.type) == TypeDef.Primitive.INT
    is Cast -> value.type == value.expressionDef.type() && isIntegerLiteral(value.expressionDef)
    is MathBinaryOperation -> isIntegerLiteral(value.left) && isIntegerLiteral(value.right)
    is MathUnaryOperation -> isIntegerLiteral(value.expression)
    // The value itself in Kotlin
    is InvokeInstanceMethod -> value.method.name == "intValue" && value.values.isEmpty() && isIntegerLiteral(value.instance)
    is IfElse, is Switch, is SwitchYieldCase -> {
        val results = resultsOf(value).filterNot { isNullLiteral(it) }
        (primitiveOf(value.type()) ?: TypeDef.Primitive.INT) == TypeDef.Primitive.INT && results.isNotEmpty() && results.all { isIntegerLiteral(it) }
    }
    else -> false
}

/** The primitive a type is, or is the box of. */
private fun primitiveOf(type: TypeDef): TypeDef.Primitive? =
    TypeHierarchy.unwrap(type) as? TypeDef.Primitive ?: KotlinConversions.unboxed(type)

/**
 * The type declaring an invoked method: the class being written or its superclass for `this` and `super`,
 * which the model names by placeholders.
 */
internal fun ownerOf(objectDef: ObjectDef?, type: TypeDef): ClassTypeDef? {
    val resolved = if (objectDef != null
        && (type == TypeDef.THIS || type == TypeDef.SUPER && objectDef !is InterfaceDef)) {
        objectDef.getContextualType(type)
    } else {
        type
    }
    return (resolved as? ClassTypeDef)?.takeIf { it != TypeDef.THIS && it != TypeDef.SUPER }
}
