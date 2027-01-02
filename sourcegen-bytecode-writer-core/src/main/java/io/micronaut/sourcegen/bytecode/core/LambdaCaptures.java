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
import io.micronaut.sourcegen.model.TypeHierarchy;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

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

    private final CaughtExceptions<?> caughtAround;
    private final List<Capture> captured = new ArrayList<>();

    private LambdaCaptures(CaughtExceptions<?> caughtAround) {
        this.caughtAround = caughtAround;
    }

    /**
     * The variables a lambda captures, in the order its body first reads them.
     *
     * <p>An exception whose catch block is known to be around the lambda is captured by its identity. Another one the lambda has
     * no catch block for is captured by its type alone, as a variable without an identity. Where there is none around the lambda
     * to capture, or only one that is not of its type, it is that of the innermost catch block of the lambda.</p>
     *
     * @param implementation The implementation of the lambda
     * @param caughtAround   The exceptions the code around the lambda can read
     * @return The captured variables
     */
    public static List<Capture> of(MethodDef implementation, CaughtExceptions<?> caughtAround) {
        LambdaCaptures captures = new LambdaCaptures(caughtAround);
        captures.visitBody(implementation, new Scope(Set.of(), List.of()));
        return List.copyOf(captures.captured);
    }

    /**
     * The name a lambda captures a variable by.
     *
     * @param variable The variable
     * @return The name of the parameter that passes it, or {@code null} for one it does not tell: a field is not captured, its
     * instance is, and there can be more than one exception of a type
     */
    @Nullable
    public static String nameOf(VariableDef variable) {
        return switch (variable) {
            case VariableDef.Local local -> local.name();
            case VariableDef.MethodParameter parameter -> parameter.name();
            case VariableDef.This ignored -> THIS;
            case VariableDef.Super ignored -> SUPER;
            case VariableDef.ExceptionVar ignored -> null;
            case VariableDef.Field ignored -> null;
            case VariableDef.StaticField ignored -> null;
        };
    }

    /**
     * The name of the parameter that passes an exception caught around the lambda: by its type, and numbered from the second
     * one of the type.
     */
    private String exceptionName(ClassTypeDef type) {
        String name = "/exception-" + type.getName().replace('.', '-');
        String numbered = name;
        for (int i = 2; isCaptured(numbered); i++) {
            numbered = name + "-" + i;
        }
        return numbered;
    }

    private boolean isCaptured(String name) {
        return captured.stream().anyMatch(capture -> capture.name().equals(name));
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
    private void visitBody(MethodDef implementation, Scope enclosing) {
        Scope declared = enclosing.nested();
        implementation.getParameters().forEach(parameter -> declared.names().add(parameter.getName()));
        implementation.getStatements().forEach(statement -> visit(statement, declared));
    }

    /**
     * Visits a statement with the variables declared before it, to which it adds the local it declares.
     */
    private void visit(StatementDef statement, Scope declared) {
        switch (statement) {
            case StatementDef.Multi multi -> multi.statements().forEach(each -> visit(each, declared));
            case StatementDef.DefineAndAssign define -> {
                visit(define.expression(), declared);
                declared.names().add(define.variable().name());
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
                aTry.catches().forEach(aCatch -> visitBlock(aCatch.statement(), declared.catching(aCatch.variable())));
                visitBlock(aTry.finallyStatement(), declared);
            }
            default -> statement.nestedExpressionsStream().forEach(expression -> visit(expression, declared));
        }
    }

    private void visitBlocks(Collection<StatementDef> blocks, Scope declared) {
        blocks.forEach(block -> visitBlock(block, declared));
    }

    /**
     * Visits a block, which keeps the locals it declares to itself.
     */
    private void visitBlock(@Nullable StatementDef block, Scope declared) {
        if (block != null) {
            visit(block, declared.nested());
        }
    }

    private void visit(ExpressionDef expression, Scope declared) {
        switch (expression) {
            case VariableDef.Field field -> visit(field.instance(), declared);
            case VariableDef.ExceptionVar exception -> visitException(exception, declared.caught());
            case VariableDef variable -> {
                String name = nameOf(variable);
                if (name != null && !declared.names().contains(name) && !isCaptured(name)) {
                    captured.add(new Capture(name, variable));
                }
            }
            case ExpressionDef.Lambda lambda -> visitBody(lambda.implementation(), declared);
            case ExpressionDef.SwitchYieldCase yieldCase -> visitBlock(yieldCase.statement(), declared);
            default -> expression.nestedExpressionsStream().forEach(nested -> visit(nested, declared));
        }
    }

    /**
     * Visits an exception the body reads, which is that of a catch block of its own or captured, as {@link CaughtExceptions}
     * finds it when the body is written.
     */
    private void visitException(VariableDef.ExceptionVar exception, List<VariableDef.ExceptionVar> caught) {
        if (caught.stream().anyMatch(exception::isSameVariable)) {
            return;
        }
        if (caughtAround.declares(exception)) {
            if (exceptions().noneMatch(exception::isSameVariable)) {
                captured.add(new Capture(exceptionName(exception.type()), exception));
            }
        } else if (Stream.concat(caught.stream(), exceptions().filter(other -> other.identity() == null))
            .noneMatch(other -> CaughtExceptions.isSameType(exception, other))
            && !readsInnermost(exception, caught)) {
            captured.add(new Capture(exceptionName(exception.type()), new VariableDef.ExceptionVar(exception.type())));
        }
    }

    /**
     * Whether an exception of a type the lambda has no catch block for is that of its innermost one all the same, as the code
     * around the lambda has none to capture, or one that is of another type while the lambda's own is of the type.
     */
    private boolean readsInnermost(VariableDef.ExceptionVar exception, List<VariableDef.ExceptionVar> caught) {
        return !caught.isEmpty() && caughtAround.exceptionOf(exception)
            .map(around -> !isOfType(around, exception) && isOfType(caught.getFirst(), exception))
            .orElse(true);
    }

    private static boolean isOfType(VariableDef.ExceptionVar caught, VariableDef.ExceptionVar exception) {
        return TypeHierarchy.inherits(caught.type(), exception.type().getName(), null);
    }

    private Stream<VariableDef.ExceptionVar> exceptions() {
        return captured.stream().map(Capture::variable)
            .filter(VariableDef.ExceptionVar.class::isInstance).map(VariableDef.ExceptionVar.class::cast);
    }

    /**
     * A variable a lambda captures.
     *
     * @param name     The name of the parameter that passes it
     * @param variable The variable
     * @since 2.3
     */
    public record Capture(String name, VariableDef variable) {
    }

    /**
     * The variables declared where a statement is.
     *
     * @param names  The names of the parameters and the locals
     * @param caught The variables of the catch blocks
     */
    private record Scope(Set<String> names, List<VariableDef.ExceptionVar> caught) {

        Scope nested() {
            return new Scope(new HashSet<>(names), caught);
        }

        Scope catching(VariableDef.ExceptionVar variable) {
            return new Scope(names, Stream.concat(Stream.of(variable), caught.stream()).toList());
        }
    }
}
