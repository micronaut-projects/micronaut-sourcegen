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
import io.micronaut.sourcegen.model.*
import io.micronaut.sourcegen.model.ExpressionDef.*
import io.micronaut.sourcegen.model.ExpressionDef.IfElse
import io.micronaut.sourcegen.model.ExpressionDef.Switch
import io.micronaut.sourcegen.model.StatementDef.*
import org.jspecify.annotations.Nullable

/*
 * The statements of a body.
 */

internal const val EXCEPTION_NAME = "e"

/** The names of the locals a statement declares, in any of its blocks. */
internal fun declaredLocals(statement: StatementDef?): List<String> = when (statement) {
    null -> emptyList()
    is DefineAndAssign -> listOf(statement.variable.name)
    is StatementDef.Multi -> statement.statements.flatMap { declaredLocals(it) }
    is StatementDef.If -> declaredLocals(statement.statement)
    is StatementDef.IfElse -> declaredLocals(statement.statement) + declaredLocals(statement.elseStatement)
    is StatementDef.Switch -> declaredLocals(statement.defaultCase) + statement.cases.values.flatMap { declaredLocals(it) }
    is StatementDef.While -> declaredLocals(statement.statement)
    is StatementDef.Synchronized -> declaredLocals(statement.statement)
    is StatementDef.Try -> declaredLocals(statement.statement) + declaredLocals(statement.finallyStatement) +
        statement.catches.flatMap { declaredLocals(it.statement) }
    else -> emptyList()
}

/** Whether a statement returns from its function, other than from its lambdas and its switch expressions. */
internal fun containsOwnReturn(statement: StatementDef): Boolean {
    var found = false
    ownReturns(statement) { found = true }
    return found
}

/**
 * The returns of a statement that return from its function, not those of its lambdas or its switch expressions,
 * nor those after a statement that cannot complete, which are not written.
 */
internal fun ownReturns(statement: StatementDef?, action: (Return) -> Unit) = ownReturns(statement, emptySet()) { returned, _ -> action(returned) }

/**
 * The same, with the variables that conditions tell are not null where each of them returns.
 *
 * @param notNull Those where the statement starts
 */
internal fun ownReturns(statement: StatementDef?, notNull: Set<String>, action: (Return, Set<String>) -> Unit) {
    if (statement is Return) {
        action(statement, notNull)
        return
    }
    for ((nested, known) in nestedStatements(statement, notNull)) {
        ownReturns(nested, known, action)
        if (statement is Multi && Completion.KOTLIN.cannotCompleteNormally(nested)) {
            break
        }
    }
}

internal fun KotlinWriteContext.renderStatementCodeBlock(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef?,
    // Whether nothing follows the statement in the body, so that returning is what falling out of it does
    tailPosition: Boolean = false
): CodeBlock {
    if (statementDef is Multi) {
        return renderMultiStatement(objectDef, methodDef, scope, statementDef, tailPosition)
    }
    val returnedVoid = (statementDef as? Return)?.expression?.takeIf { it.type() == TypeDef.VOID }
    if (returnedVoid != null) {
        return renderVoidReturn(objectDef, methodDef, scope, returnedVoid, tailPosition)
    }
    if (statementDef is StatementDef.Try) {
        return renderTry(objectDef, methodDef, scope, statementDef, tailPosition)
    }
    if (statementDef is StatementDef.Synchronized) {
        val builder: CodeBlock.Builder = CodeBlock.builder()
        builder.add("synchronized(")
        builder.add(renderExpressionCode(objectDef, methodDef, scope, statementDef.monitor(), true))
        builder.add(") {\n")
        builder.indent()
        builder.add(renderStatementCodeBlock(objectDef, methodDef, scope, statementDef.statement(), tailPosition))
        builder.unindent()
        builder.add("}\n")
        return builder.build()
    }
    if (statementDef is StatementDef.If) {
        val builder: CodeBlock.Builder =
            CodeBlock.builder()
        builder.add("if (")
        builder.add(renderExpressionCode(objectDef, methodDef, scope, statementDef.condition))
        builder.add(") {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statementDef.statement, tailPosition, notNullWhen(statementDef.condition, true)))
        builder.unindent()
        builder.add("}\n")
        scope.markNotNull(notNullAfter(statementDef))
        return builder.build()
    }
    if (statementDef is StatementDef.IfElse) {
        val builder: CodeBlock.Builder = CodeBlock.builder()
        builder.add("if (")
        builder.add(renderExpressionCode(objectDef, methodDef, scope, statementDef.condition))
        builder.add(") {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statementDef.statement, tailPosition, notNullWhen(statementDef.condition, true)))
        builder.unindent()
        builder.add("} else {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statementDef.elseStatement, tailPosition, notNullWhen(statementDef.condition, false)))
        builder.unindent()
        builder.add("}\n")
        scope.markNotNull(notNullAfter(statementDef))
        return builder.build()
    }
    if (statementDef is StatementDef.Switch) {
        return renderSwitchStatement(objectDef, methodDef, scope, statementDef, tailPosition)
    }
    if (statementDef is While) {
        val builder: CodeBlock.Builder =
            CodeBlock.builder()
        builder.add("while (")
        builder.add(renderExpressionCode(objectDef, methodDef, scope, statementDef.expression))
        builder.add(") {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statementDef.statement, false, notNullWhen(statementDef.expression, true)))
        builder.unindent()
        builder.add("}\n")
        return builder.build()
    }
    if (statementDef != null && containsBlockBodyLambda(statementDef)) {
        return CodeBlock.builder().add(renderStatement(objectDef, methodDef, scope, statementDef)).add("\n").build()
    }
    return CodeBlock.builder()
        .addStatement("%L", renderStatement(objectDef, methodDef, scope, statementDef))
        .build()
}

/**
 * The statement of a branch, a loop or a case, which need not be reached.
 *
 * @param notNull The variables that are not null in it, by its condition
 */
private fun KotlinWriteContext.renderBranch(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef?,
    tailPosition: Boolean,
    notNull: Set<String> = emptySet()
): CodeBlock = scope.whereNotNull(notNull) { renderStatementCodeBlock(objectDef, methodDef, scope, statementDef, tailPosition) }

private fun KotlinWriteContext.renderMultiStatement(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: Multi,
    tailPosition: Boolean
): CodeBlock {
    val builder: CodeBlock.Builder =
        CodeBlock.builder()
    for ((index, statement) in statementDef.statements.withIndex()) {
        builder.add(renderStatementCodeBlock(objectDef, methodDef, scope, statement,
            tailPosition && index == statementDef.statements.size - 1))
        if (Completion.KOTLIN.cannotCompleteNormally(statement)) {
            // The model may append a fallback after an exhaustive statement, such as a return null
            break
        }
    }
    return builder.build()
}

private fun KotlinWriteContext.renderVoidReturn(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    returnedVoid: ExpressionDef,
    tailPosition: Boolean
): CodeBlock {
    // A void invocation cannot be returned in source. Where the statement is not in tail position - a
    // branch of a conditional, say - the call is followed by the return it stands for, which execution
    // would otherwise fall through
    val builder = CodeBlock.builder()
        .addStatement("%L", renderExpressionCode(objectDef, methodDef, scope, returnedVoid))
    if (!tailPosition) {
        builder.addStatement(if (scope.returnLabel == null) "return" else "return@${scope.returnLabel}")
    }
    return builder.build()
}

internal fun isBlockBody(lambda: Lambda): Boolean =
    !(lambda.implementation.statements.size == 1 && lambda.implementation.statements[0] is Return
        && (lambda.implementation.statements[0] as Return).expression != null)

private fun containsBlockBodyLambda(statementDef: StatementDef): Boolean =
    statementDef.nestedExpressionsStream().anyMatch { containsBlockBodyLambda(it) }

private fun containsBlockBodyLambda(expressionDef: ExpressionDef): Boolean {
    if (expressionDef is Lambda) {
        return isBlockBody(expressionDef)
            || expressionDef.implementation.statements.any { containsBlockBodyLambda(it) }
    }
    return expressionDef.nestedExpressionsStream().anyMatch { containsBlockBodyLambda(it) }
}

private fun KotlinWriteContext.renderTry(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef.Try,
    tailPosition: Boolean = false
): CodeBlock {
    val builder: CodeBlock.Builder = CodeBlock.builder()
    builder.add("try {\n")
    builder.indent()
    builder.add(renderBranch(objectDef, methodDef, scope, statementDef.statement(), tailPosition))
    builder.unindent()
    for (aCatch in statementDef.catches()) {
        // Kotlin warns about shadowing, so a nested catch gets a name of its own
        val exceptionLocal = scope.allocate(EXCEPTION_NAME)
        builder.add("} catch (%L: %T) {\n", exceptionLocal, asType(aCatch.exception(), objectDef))
        builder.indent()
        val catchScope = scope.nested(null)
        catchScope.rename(EXCEPTION_NAME, exceptionLocal)
        builder.add(renderStatementCodeBlock(objectDef, methodDef, catchScope, aCatch.statement(), tailPosition))
        builder.unindent()
    }
    val finallyStatement = statementDef.finallyStatement()
    if (finallyStatement != null) {
        builder.add("} finally {\n")
        builder.indent()
        // Never the tail: a return here discards an exception or a return of the try, which falling out of
        // the block does not
        builder.add(renderStatementCodeBlock(objectDef, methodDef, scope, finallyStatement, false))
        builder.unindent()
    }
    builder.add("}\n")
    return builder.build()
}

private fun KotlinWriteContext.renderSwitchStatement(
    objectDef: @Nullable ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef.Switch,
    tailPosition: Boolean = false
): CodeBlock {
    val builder: CodeBlock.Builder = CodeBlock.builder()
    builder.add("when (")
    builder.add(renderExpressionCode(objectDef, methodDef, scope, statementDef.expression))
    builder.add(") {\n")
    builder.indent()
    for ((key, statement) in statementDef.cases) {
        // A key is one of the type of the subject: `1.toByte()` for a byte, which `1` is not
        builder.add(renderConstantExpression(
            KotlinConversions.coerceSwitchKey(key, statementDef.expression.type()) as? Constant ?: key, methodDef, scope))
        builder.add("-> {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statement, tailPosition))
        builder.unindent()
        builder.add("}\n")
    }
    if (statementDef.defaultCase != null) {
        builder.add("else -> {\n")
        builder.indent()
        builder.add(renderBranch(objectDef, methodDef, scope, statementDef.defaultCase, tailPosition))
        builder.unindent()
        builder.add("}\n")
    } else if (isEnumOrBoolean(statementDef.expression.type(), statementDef.cases.keys)) {
        // A `when` on an enum or a boolean has to be exhaustive, a switch without a default matches nothing else
        builder.add("else -> {}\n")
    }
    builder.unindent()
    builder.add("}\n")
    return builder.build()
}

private fun isEnumOrBoolean(type: TypeDef, keys: Collection<Constant>): Boolean {
    val unwrapped = TypeHierarchy.unwrap(type)
    return unwrapped == TypeDef.Primitive.BOOLEAN || (unwrapped as? ClassTypeDef)?.name == "java.lang.Boolean"
        || (unwrapped as? ClassTypeDef)?.isEnum == true || loadedClass(unwrapped)?.isEnum == true
        || keys.any { key -> (key.type as? ClassTypeDef)?.isEnum == true || key.value is Enum<*> }
}

private fun KotlinWriteContext.renderStatement(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef?
): CodeBlock {
    // A constructor calls `super(..)` in its header, see renderBody: Kotlin has no such statement
    if (statementDef is Throw) {
        return CodeBlock.builder()
            .add("throw ")
            .add(renderExpressionCode(objectDef, methodDef, scope, statementDef.expression))
            .build()
    }
    if (statementDef is Return) {
        return renderReturn(objectDef, methodDef, scope, statementDef)
    }
    if (statementDef is PutField || statementDef is PutStaticField) {
        val field = if (statementDef is PutField) statementDef.field else (statementDef as PutStaticField).field
        val value = if (statementDef is PutField) statementDef.expression else (statementDef as PutStaticField).expression
        return renderAssignment(objectDef, methodDef, scope, field, value)
    }
    if (statementDef is Assign) {
        return renderAssignment(objectDef, methodDef, scope, statementDef.variable, statementDef.expression)
    }
    if (statementDef is DefineAndAssign) {
        return renderDefineAndAssign(objectDef, methodDef, scope, statementDef)
    }
    if (statementDef is ExpressionDef) {
        return renderExpressionCode(objectDef, methodDef, scope, statementDef)
    }

    throw IllegalStateException("Unrecognized statement: $statementDef")
}

private fun KotlinWriteContext.renderAssignment(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    variable: VariableDef,
    value: ExpressionDef
): CodeBlock {
    // A field holding the JVM default is a nullable property
    val nullable = isMaybeNull(objectDef, methodDef, variable, scope)
    val rendered = renderAssigned(objectDef, methodDef, scope, value, variable.type(), nullable)
    val type = if (isNullLiteral(value)) null else fieldTypeOfJava(objectDef, methodDef, variable)
    return CodeBlock.of("%L = %L", renderVariableName(objectDef, methodDef, scope, variable, true), castToTypeOfJava(rendered, type, nullable || variable.type().isNullable))
}

private fun KotlinWriteContext.renderReturn(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: Return
): CodeBlock {
    val returned: ExpressionDef? = statementDef.expression
    if (returned == null) {
        // The early return of a void method, or of a lambda that returns nothing
        return CodeBlock.of(if (scope.returnLabel == null) "return" else "return@${scope.returnLabel}")
    }
    if (returned.type() == TypeDef.VOID) {
        // Returning a void invocation is a plain call in source
        return renderExpressionCode(objectDef, methodDef, scope, returned)
    }
    return CodeBlock.of(if (scope.returnLabel == null) "return %L" else "return@${scope.returnLabel} %L", renderReturned(objectDef, methodDef, scope, returned))
}

/** The value of a return, as what the function declares. */
private fun KotlinWriteContext.renderReturned(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    returned: ExpressionDef
): CodeBlock {
    scope.returnType?.let { return renderYielded(objectDef, methodDef, scope, returned, it) }
    val returnType = methodDef.returnType
    val value = asReturned(returned, returnType)
    val acceptsNull = enclosingFunctions.any { it === methodDef } && returnsNullable(objectDef, methodDef)
    val rendered = renderAssigned(objectDef, methodDef, scope, value, returnType, acceptsNull)
    val comparable = if (declaresComparableOfJava(objectDef, methodDef, SignaturePart.resultOf(methodDef))) asTypeOfJava(returnType, objectDef, methodDef) else null
    val cloned = (returnType.isNullable || canBeNullLiteral(value)) && overridesClone(objectDef, methodDef)
    val result = castToTypeOfJava(rendered, comparable, cloned || acceptsNull || returnType.isNullable)
    if (!cloned) {
        return result
    }
    // The result of Kotlin's is not null, which is not checked of an element of a list
    val type = (comparable ?: asType(returnType, objectDef, methodDef)).copy(nullable = false)
    return CodeBlock.of("(kotlin.collections.listOf<%T>(%L) as %T)[0]", type.copy(nullable = true), result, LIST.parameterizedBy(type))
}

/** The value of a return of a lambda, or of a case of a switch expression. */
private fun KotlinWriteContext.renderYielded(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    returned: ExpressionDef,
    type: TypeDef
): CodeBlock {
    if (!scope.yieldsNullable) {
        renderVariableNull(objectDef, methodDef, scope, returned, type)?.let { return it }
    }
    val yielded = KotlinConversions.coerce(returned, type)
    val rendered = if (isPrimitiveType(type) || isWrittenAsItsType(yielded, type)) {
        val written = renderResult(objectDef, methodDef, scope, yielded, type, scope.yieldsNullable)
        renderRefusedNull(objectDef, methodDef, scope, yielded.cast(type), type, written)
    } else {
        val value = asReturned(returned, type)
        renderRefusedNull(objectDef, methodDef, scope, value, type, renderAssigned(objectDef, methodDef, scope, value, type, scope.yieldsNullable))
    }
    return castToTypeOfJava(rendered, scope.comparableOfJava, !scope.refusesNull && (scope.yieldsNullable || type.isNullable))
}

/** A returned value, cast to the type of the function where it may not have it. */
private fun asReturned(returned: ExpressionDef, type: TypeDef): ExpressionDef =
    if (type != TypeDef.VOID && requiresImplicitReturnCast(type, returned.type())) returned.cast(type) else returned

private fun KotlinWriteContext.renderDefineAndAssign(
    objectDef: ObjectDef?,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: DefineAndAssign
): CodeBlock {
    // A local the model assigns `null`, or of a wrapper, is nullable
    val nullable = isNullableLocal(statementDef.variable, methodDef, objectDef)
    val definition = CodeBlock.builder()
        .add("var %N:%T", statementDef.variable.name, asType(statementDef.variable.type, objectDef, methodDef)
            .let { if (nullable) it.copy(nullable = true) else it })
        .add(" = ")
        .add(renderAssigned(objectDef, methodDef, scope, statementDef.expression, statementDef.variable.type, nullable))
        .build()
    // Declared only after the initializer is rendered - a lambda in it cannot see the variable
    scope.declareLocal(statementDef.variable.name, nullable)
    return definition
}

internal fun KotlinWriteContext.renderYield(
    builder: CodeBlock.Builder,
    methodDef: MethodDef,
    scope: KotlinRenderScope,
    statementDef: StatementDef,
    objectDef: ObjectDef?,
    type: TypeDef,
    typesLiterals: Boolean
) {
    if (statementDef is StatementDef.Return) {
        // The value of the branch is its last expression: a `return` would leave the function
        val result = statementDef.expression?.let { KotlinConversions.coerce(it, type) }
        val rendered = renderResult(objectDef, methodDef, scope, result, type, scope.yieldsNullable || result != null && isNullCast(result, type))
        builder.addStatement("%L", if (result == null) rendered else typedResult(objectDef, methodDef, scope, result, rendered, type, scope.yieldsNullable, typesLiterals))
    } else {
        throw java.lang.IllegalStateException("The last statement of SwitchYieldCase should be a return. Found: $statementDef")
    }
}
