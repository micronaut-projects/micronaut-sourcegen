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

import io.micronaut.sourcegen.model.ClassDef
import io.micronaut.sourcegen.model.ClassTypeDef
import io.micronaut.sourcegen.model.EnumDef
import io.micronaut.sourcegen.model.ExpressionDef
import io.micronaut.sourcegen.model.MethodDef
import io.micronaut.sourcegen.model.ObjectDef
import io.micronaut.sourcegen.model.StatementDef
import io.micronaut.sourcegen.model.TypeDef
import io.micronaut.sourcegen.model.TypeHierarchy
import io.micronaut.sourcegen.model.VariableDef

/**
 * The private members of the nested types of a file that code outside them uses. Java lets the types of a nest use
 * each other's private members; Kotlin only lets a nested type use those of the types enclosing it, so such a member
 * is written without `private`.
 *
 * @param accessed The members, as `binary name of the owner#member name`, a constructor named `<init>`
 */
internal class KotlinNestAccess private constructor(private val accessed: Set<String>) {

    /**
     * @param owner  The definition declaring the member
     * @param member The member name, `<init>` for a constructor
     * @return Whether code of the file outside the owner, and outside the types it encloses, uses the member
     */
    fun isUsedOutside(owner: ObjectDef, member: String): Boolean = "${owner.asTypeDef().name}#$member" in accessed

    companion object {

        private val NONE = KotlinNestAccess(emptySet())

        /**
         * @param outermost The top level definition of the file
         * @return The members its nested types have to expose to the rest of the file
         */
        fun of(outermost: ObjectDef): KotlinNestAccess {
            val definitions = LinkedHashMap<String, ObjectDef>()
            collect(outermost, definitions)
            if (definitions.size < 2) {
                return NONE
            }
            val accessed = HashSet<String>()
            for ((name, definition) in definitions) {
                collectAccesses(name, definition, definitions, accessed)
            }
            return KotlinNestAccess(accessed)
        }

        /** Records the members of the other types of the file a definition uses. */
        private fun collectAccesses(name: String, definition: ObjectDef, definitions: Map<String, ObjectDef>, accessed: MutableSet<String>) {
            val record = { owner: TypeDef?, member: String -> recordAccess(name, owner, member, definitions, accessed) }
            forEachExpression(definition) { expression ->
                when (expression) {
                    is ExpressionDef.InvokeInstanceMethod -> record(
                        if (expression.instance is VariableDef.This) definition.asTypeDef() else expression.instance.type(),
                        if (expression.method.isConstructor) "<init>" else expression.method.name
                    )
                    is ExpressionDef.InvokeStaticMethod -> record(expression.classDef, expression.method.name)
                    is ExpressionDef.NewInstance -> record(expression.type, "<init>")
                    is VariableDef.Field -> record(
                        if (expression.declaringType == TypeDef.THIS) definition.asTypeDef() else expression.declaringType,
                        expression.name
                    )
                    is VariableDef.StaticField -> record(expression.ownerType, expression.name)
                    else -> Unit
                }
            }
        }

        private fun recordAccess(name: String, owner: TypeDef?, member: String, definitions: Map<String, ObjectDef>, accessed: MutableSet<String>) {
            val ownerName = ((TypeHierarchy.unwrap(owner ?: TypeDef.OBJECT) as? ClassTypeDef)
                ?.let { (it as? ClassTypeDef.Parameterized)?.rawType ?: it })?.name
            // A type may use the private members of the types enclosing it, and its own
            if (ownerName != null && ownerName in definitions && ownerName != name && !name.startsWith("$ownerName$")) {
                accessed.add("$ownerName#$member")
            }
        }

        private fun collect(definition: ObjectDef, definitions: MutableMap<String, ObjectDef>) {
            definitions[definition.asTypeDef().name] = definition
            definition.innerTypes.forEach { collect(it, definitions) }
        }
    }
}

/**
 * Visits every expression a definition's own code holds - its methods, its static initializer, the initializers of
 * its fields and the arguments of its enum constants - not those of its nested types.
 *
 * @param definition The definition
 * @param action     The visitor
 */
internal fun forEachExpression(definition: ObjectDef, action: (ExpressionDef) -> Unit) {
    definition.methods.forEach { method -> method.statements.forEach { forEachExpression(it, action) } }
    when (definition) {
        is ClassDef -> {
            definition.staticInitializer?.let { forEachExpression(it, action) }
            definition.fields.forEach { field -> field.initializer.ifPresent { visitExpressions(it, action) } }
        }
        is EnumDef -> {
            definition.fields.forEach { field -> field.initializer.ifPresent { visitExpressions(it, action) } }
            definition.enumConstants.forEach { constant -> constant.constructorArgs.forEach { visitExpressions(it, action) } }
        }
        else -> Unit
    }
}

/**
 * Visits every expression of a statement, the bodies of its lambdas and of the cases of its switch expressions too.
 *
 * @param statement The statement
 * @param action    The visitor
 */
internal fun forEachExpression(statement: StatementDef, action: (ExpressionDef) -> Unit) {
    if (statement is ExpressionDef) {
        visitExpressions(statement, action)
    } else {
        statement.nestedExpressionsStream().forEach { visitExpressions(it, action) }
    }
}

/**
 * Visits a statement and every statement nested in it: in its blocks, and in the bodies of the lambdas and of the
 * switch expression cases of its expressions.
 *
 * @param statement The statement
 * @param action    The visitor
 */
internal fun forEachStatement(statement: StatementDef?, action: (StatementDef) -> Unit) {
    forEachStatement(statement, emptySet(), { lambda, _ -> lambda.statements.forEach { forEachStatement(it, action) } }) { visited, _ -> action(visited) }
}

/**
 * The same, with the variables that conditions tell are not null where each of them starts.
 *
 * @param notNull Those where the statement starts
 * @param ofLambda What to do with a lambda instead of visiting its statements, and with the variables that are not null where it is written
 */
internal fun forEachStatement(
    statement: StatementDef?,
    notNull: Set<String>,
    ofLambda: (MethodDef, Set<String>) -> Unit,
    action: (StatementDef, Set<String>) -> Unit
) {
    if (statement == null) {
        return
    }
    action(statement, notNull)
    nestedStatements(statement, notNull).forEach { (nested, known) -> forEachStatement(nested, known, ofLambda, action) }
    // The statements of the lambdas and of the switch expressions of the statement's own expressions
    val own = if (statement is ExpressionDef) listOf(statement) else when (statement) {
        is StatementDef.Multi, is StatementDef.Try -> emptyList()
        is StatementDef.If -> listOf(statement.condition)
        is StatementDef.IfElse -> listOf(statement.condition)
        is StatementDef.While -> listOf(statement.expression)
        is StatementDef.Synchronized -> listOf(statement.monitor)
        is StatementDef.Switch -> listOf(statement.expression)
        else -> statement.nestedExpressionsStream().toList()
    }
    own.forEach { expression ->
        visitOwnExpressions(expression) { nested ->
            when (nested) {
                // A parameter hides another variable of its name
                is ExpressionDef.Lambda -> ofLambda(nested.implementation, notNull - nested.implementation.parameters.map { it.name }.toSet())
                is ExpressionDef.SwitchYieldCase -> forEachStatement(nested.statement, notNull, ofLambda, action)
                else -> Unit
            }
        }
    }
}

/** The statements a statement is made of, each with the variables that conditions tell are not null where it starts, or that are where the statement does. */
internal fun nestedStatements(statement: StatementDef?, notNull: Set<String>): List<Pair<StatementDef, Set<String>>> = when (statement) {
    is StatementDef.Multi -> {
        var known = notNull
        statement.statements.map { nested ->
            (nested to known).also {
                // So does a local of a lambda
                known = (if (nested is StatementDef.DefineAndAssign) known - nested.variable.name else known) + notNullAfter(nested)
            }
        }
    }
    is StatementDef.If -> listOf(statement.statement to notNull + notNullWhen(statement.condition, true))
    is StatementDef.IfElse -> listOf(
        statement.statement to notNull + notNullWhen(statement.condition, true),
        statement.elseStatement to notNull + notNullWhen(statement.condition, false)
    )
    is StatementDef.While -> listOf(statement.statement to notNull + notNullWhen(statement.expression, true))
    is StatementDef.Synchronized -> listOf(statement.statement to notNull)
    is StatementDef.Switch -> (statement.cases.values + listOfNotNull(statement.defaultCase)).map { it to notNull }
    is StatementDef.Try -> (listOf(statement.statement) + statement.catches.map { it.statement } + listOfNotNull(statement.finallyStatement)).map { it to notNull }
    else -> emptyList()
}

/** Visits an expression and every one nested in it, but for the bodies of its lambdas and of the cases of its switches. */
private fun visitOwnExpressions(expression: ExpressionDef, action: (ExpressionDef) -> Unit) {
    action(expression)
    expression.nestedExpressionsStream().forEach { visitOwnExpressions(it, action) }
}

/** Visits an expression and every one nested in it, also in the bodies of its lambdas and of the cases of its switches. */
internal fun visitExpressions(expression: ExpressionDef, action: (ExpressionDef) -> Unit) {
    action(expression)
    expression.nestedExpressionsStream().forEach { visitExpressions(it, action) }
    when (expression) {
        is ExpressionDef.Lambda -> expression.implementation.statements.forEach { forEachExpression(it, action) }
        is ExpressionDef.SwitchYieldCase -> forEachExpression(expression.statement, action)
        else -> Unit
    }
}
