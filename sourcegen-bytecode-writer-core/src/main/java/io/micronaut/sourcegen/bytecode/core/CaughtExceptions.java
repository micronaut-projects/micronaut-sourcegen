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
import io.micronaut.sourcegen.model.VariableDef;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntFunction;
import java.util.function.Predicate;

/**
 * The exceptions the code being written can read: those of the catch blocks it is in, and those the lambda it is in captures.
 *
 * <p>A variable reads the exception of the catch block that declares it. Where none is known to, as the variable or the block
 * has no identity, it reads the one of the innermost catch block for its type, or else of the innermost one.</p>
 *
 * @param blocks   The exceptions of the catch blocks, innermost first
 * @param captured The exceptions the lambda captures
 * @param <L>      Where a writer holds an exception
 * @since 2.3
 */
@Internal
public record CaughtExceptions<L>(List<Caught<L>> blocks, List<Caught<L>> captured) {

    /**
     * The exceptions at the start of a method, which are those it captures if it is the one of a lambda.
     *
     * @param captures  The variables the lambda captures, which are its first parameters, or none
     * @param parameter Where the parameter at an index is held
     * @param <L>       Where a writer holds an exception
     * @return The exceptions
     */
    public static <L> CaughtExceptions<L> of(List<LambdaCaptures.Capture> captures, IntFunction<L> parameter) {
        List<Caught<L>> captured = new ArrayList<>();
        for (int i = 0; i < captures.size(); i++) {
            if (captures.get(i).variable() instanceof VariableDef.ExceptionVar exception) {
                captured.add(new Caught<>(exception, parameter.apply(i)));
            }
        }
        return new CaughtExceptions<>(List.of(), List.copyOf(captured));
    }

    /**
     * The exceptions in a catch block.
     *
     * @param variable The variable the catch block declares
     * @param location Where its exception is held
     * @return The exceptions
     */
    public CaughtExceptions<L> catching(VariableDef.ExceptionVar variable, L location) {
        List<Caught<L>> nested = new ArrayList<>(blocks.size() + 1);
        nested.add(new Caught<>(variable, location));
        nested.addAll(blocks);
        return new CaughtExceptions<>(List.copyOf(nested), captured);
    }

    /**
     * Whether the catch block that declares a variable is known, and its exception can be read.
     *
     * @param variable The variable
     * @return Whether its exception is one of these for certain
     */
    public boolean declares(VariableDef.ExceptionVar variable) {
        return declared(variable).isPresent();
    }

    /**
     * The exception a variable reads, be it only the innermost one.
     *
     * @param variable The variable
     * @return The variable of the catch block whose exception it is, or nothing outside of a catch block
     */
    public Optional<VariableDef.ExceptionVar> exceptionOf(VariableDef.ExceptionVar variable) {
        return read(variable).map(Caught::variable);
    }

    /**
     * Where the exception a variable reads is held.
     *
     * @param variable The variable
     * @return The location
     * @throws IllegalStateException Outside of a catch block
     */
    public L locationOf(VariableDef.ExceptionVar variable) {
        return read(variable)
            .orElseThrow(() -> new IllegalStateException("Accessing an exception outside of a catch block: " + variable.type().getName()))
            .location();
    }

    /**
     * Whether two variables are for the same type, which is all that tells them apart where they have no identity.
     */
    static boolean isSameType(VariableDef.ExceptionVar variable, VariableDef.ExceptionVar other) {
        return variable.type().getName().equals(other.type().getName());
    }

    private Optional<Caught<L>> read(VariableDef.ExceptionVar variable) {
        return declared(variable)
            .or(() -> first(blocks, exception -> isSameType(exception, variable)))
            // One captured by its type: an exception captured by its identity is that of another variable
            .or(() -> first(captured, exception -> exception.identity() == null && isSameType(exception, variable)))
            .or(() -> blocks.stream().findFirst());
    }

    private Optional<Caught<L>> declared(VariableDef.ExceptionVar variable) {
        return first(blocks, variable::isSameVariable).or(() -> first(captured, variable::isSameVariable));
    }

    private static <L> Optional<Caught<L>> first(List<Caught<L>> exceptions, Predicate<VariableDef.ExceptionVar> condition) {
        return exceptions.stream().filter(exception -> condition.test(exception.variable())).findFirst();
    }

    /**
     * An exception that can be read.
     *
     * @param variable The variable of the catch block, or the one a lambda captures
     * @param location Where the exception is held
     * @param <L>      Where a writer holds an exception
     * @since 2.3
     */
    public record Caught<L>(VariableDef.ExceptionVar variable, L location) {
    }
}
