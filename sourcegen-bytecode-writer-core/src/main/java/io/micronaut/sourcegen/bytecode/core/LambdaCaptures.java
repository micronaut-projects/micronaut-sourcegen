/*
 * Copyright 2017-2027 original authors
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
package io.micronaut.sourcegen.bytecode.core;

import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The variables a lambda captures: those its body reads from around it, and not the parameters, the locals and the caught
 * exceptions it declares itself. A lambda is written as a static method, which takes them as its first parameters.
 *
 * <p>A parameter that passes no variable with a name, but the receiver or an exception, is named with a leading slash. A class
 * file allows none in a name, so no variable of the body can have that name. {@link #writtenName} is the name to write.</p>
 *
 * @since 2.3
 */
@Internal
public final class LambdaCaptures {

    /**
     * The name of the parameter that passes the receiver.
     */
    public static final String THIS = "/this";

    /**
     * The name of the parameter that passes the receiver a body makes special calls on.
     */
    public static final String SUPER = "/super";

    private final Map<String, VariableDef> captured = new LinkedHashMap<>();

    private LambdaCaptures() {
    }

    /**
     * The variables a lambda captures, in the order its body first reads them.
     *
     * @param implementation The implementation of the lambda
     * @return The captured variables
     */
    public static List<VariableDef> of(MethodDef implementation) {
        LambdaCaptures captures = new LambdaCaptures();
        captures.visitBody(implementation, Set.of());
        return List.copyOf(captures.captured.values());
    }

    /**
     * The name a lambda captures a variable by.
     *
     * @param variable The variable
     * @return The name of the parameter that passes it, or {@code null} for a field, which is not captured: its instance is
     */
    @Nullable
    public static String nameOf(VariableDef variable) {
        return switch (variable) {
            case VariableDef.Local local -> local.name();
            case VariableDef.MethodParameter parameter -> parameter.name();
            case VariableDef.This ignored -> THIS;
            case VariableDef.Super ignored -> SUPER;
            case VariableDef.ExceptionVar exception -> exceptionName(exception.type());
            case VariableDef.Field ignored -> null;
            case VariableDef.StaticField ignored -> null;
        };
    }

    /**
     * The name of an exception caught, and of the parameter that passes one caught around the lambda. The model tells
     * exceptions apart by their type alone.
     *
     * @param type The type of the exception
     * @return The name
     */
    public static String exceptionName(ClassTypeDef type) {
        return "/exception-" + type.getName().replace('.', '-');
    }

    /**
     * The name of a parameter in the class file.
     *
     * @param name The name of a parameter or a local, which can be one of this class
     * @return The name to write
     */
    public static String writtenName(String name) {
        return name.startsWith("/") ? name.substring(1) : name;
    }

    /**
     * Visits the body of the lambda, or of one in it, which reads the variables the lambda declares and has the lambda
     * capture the rest.
     */
    private void visitBody(MethodDef implementation, Set<String> enclosing) {
        Set<String> declared = new HashSet<>(enclosing);
        implementation.getParameters().forEach(parameter -> declared.add(parameter.getName()));
        implementation.getStatements().forEach(statement -> visit(statement, declared));
    }

    /**
     * Visits a statement with the names declared before it, to which it adds the local it declares.
     */
    private void visit(StatementDef statement, Set<String> declared) {
        switch (statement) {
            case StatementDef.Multi multi -> multi.statements().forEach(each -> visit(each, declared));
            case StatementDef.DefineAndAssign define -> {
                visit(define.expression(), declared);
                declared.add(define.variable().name());
            }
            case StatementDef.If anIf -> {
                visit(anIf.condition(), declared);
                visitBlock(anIf.statement(), declared);
            }
            case StatementDef.IfElse ifElse -> {
                visit(ifElse.condition(), declared);
                visitBlock(ifElse.statement(), declared);
                visitBlock(ifElse.elseStatement(), declared);
            }
            case StatementDef.Switch aSwitch -> {
                visit(aSwitch.expression(), declared);
                visitBlocks(aSwitch.cases().values(), declared);
                visitBlock(aSwitch.defaultCase(), declared);
            }
            case StatementDef.While aWhile -> {
                visit(aWhile.expression(), declared);
                visitBlock(aWhile.statement(), declared);
            }
            case StatementDef.Synchronized aSynchronized -> {
                visit(aSynchronized.monitor(), declared);
                visitBlock(aSynchronized.statement(), declared);
            }
            case StatementDef.Try aTry -> {
                visitBlock(aTry.statement(), declared);
                for (StatementDef.Try.Catch aCatch : aTry.catches()) {
                    Set<String> caught = new HashSet<>(declared);
                    caught.add(exceptionName(aCatch.exception()));
                    visitBlock(aCatch.statement(), caught);
                }
                visitBlock(aTry.finallyStatement(), declared);
            }
            default -> statement.nestedExpressionsStream().forEach(expression -> visit(expression, declared));
        }
    }

    private void visitBlocks(Collection<StatementDef> blocks, Set<String> declared) {
        blocks.forEach(block -> visitBlock(block, declared));
    }

    /**
     * Visits a block, which keeps the locals it declares to itself.
     */
    private void visitBlock(@Nullable StatementDef block, Set<String> declared) {
        if (block != null) {
            visit(block, new HashSet<>(declared));
        }
    }

    private void visit(ExpressionDef expression, Set<String> declared) {
        switch (expression) {
            case VariableDef.Field field -> visit(field.instance(), declared);
            case VariableDef variable -> {
                String name = nameOf(variable);
                if (name != null && !declared.contains(name)) {
                    captured.putIfAbsent(name, variable);
                }
            }
            case ExpressionDef.Lambda lambda -> visitBody(lambda.implementation(), declared);
            case ExpressionDef.SwitchYieldCase yieldCase -> visitBlock(yieldCase.statement(), declared);
            default -> expression.nestedExpressionsStream().forEach(nested -> visit(nested, declared));
        }
    }
}
