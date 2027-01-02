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
package io.micronaut.sourcegen.bytecode.tck;

import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import javax.lang.model.element.Modifier;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Which exception a variable of a catch block reads, where catch blocks are in one another: that of the block it was
 * declared by, whatever the types of the others.
 *
 * <p>The programs are public, so that the source generators can be tested with the same ones. A backend runs these tests by
 * extending this class and implementing {@link #write(io.micronaut.sourcegen.model.ObjectDef)}.
 *
 * @since 2.3
 */
public abstract class CaughtExceptionTck extends AbstractByteCodeWriterTck {

    private static final Class<IllegalStateException> STATE = IllegalStateException.class;
    private static final Class<IllegalArgumentException> ARGUMENT = IllegalArgumentException.class;
    private static final ClassTypeDef BUILDER = ClassTypeDef.of(StringBuilder.class);
    private static final String FIRST = "first";
    private static final String SECOND = "second";
    private static final String THIRD = "third";

    /**
     * Each program reads the messages of the exceptions it names.
     *
     * @param program The program
     * @throws Exception If the generated class cannot be used
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("programs")
    public void readsTheExceptionOfTheCatchBlockThatDeclaresIt(Program program) throws Exception {
        Class<?> type = define(program.definition("test.caught.Program"));
        assertEquals(program.expected(), String.valueOf(type.getMethod("run").invoke(type.getConstructor().newInstance())));
        for (Method method : type.getDeclaredMethods()) {
            // Reflection refuses a parameter name that a class file does not allow
            assertEquals(method.getParameterCount(), Arrays.stream(method.getParameters()).map(Parameter::getName).distinct().count(), method.getName());
        }
    }

    /**
     * A variable without an identity reads the exception of the innermost catch block for its type, and otherwise of the
     * innermost one, in a lambda too.
     *
     * @throws Exception If the generated class cannot be used
     */
    @Test
    public void readsAnExceptionByItsTypeWithoutAnIdentity() throws Exception {
        var state = new VariableDef.ExceptionVar(ClassTypeDef.of(STATE));
        var argument = new VariableDef.ExceptionVar(ClassTypeDef.of(ARGUMENT));
        var runtime = new VariableDef.ExceptionVar(ClassTypeDef.of(RuntimeException.class));
        List<Program> programs = new ArrayList<>();
        programs.add(new Program("for the same type", "second", () ->
            caughtByType(STATE, FIRST, caughtByType(STATE, SECOND, messages(state).returning()))));
        programs.add(new Program("for different types", "first,second", () ->
            caughtByType(STATE, FIRST, caughtByType(ARGUMENT, SECOND, messages(state, argument).returning()))));
        programs.add(new Program("for a type of no catch block", "second", () ->
            caughtByType(STATE, FIRST, caughtByType(ARGUMENT, SECOND, messages(runtime).returning()))));
        programs.add(new Program("in a lambda of the catch blocks", "first,second", () ->
            caughtByType(STATE, FIRST, caughtByType(ARGUMENT, SECOND, supplying(() -> messages(state, argument).returning()).returning()))));
        programs.add(new Program("in a catch block of a lambda", "second", () ->
            caughtByType(STATE, FIRST, supplying(() -> caughtByType(STATE, SECOND, messages(state).returning())).returning())));
        programs.add(new Program("for a type of no catch block, in the one of a lambda", "first", () ->
            supplying(() -> caughtByType(STATE, FIRST, messages(runtime).returning())).returning()));
        programs.add(new Program("for a type of no catch block, in the one of a lambda in a lambda", "first", () ->
            supplying(() -> supplying(() -> caughtByType(STATE, FIRST, messages(runtime).returning())).returning()).returning()));
        // The lambda captures the exception around it, as its own is not for the type either
        programs.add(new Program("for a type of no catch block, in the one of a lambda in another", "first", () ->
            caughtByType(ARGUMENT, FIRST, supplying(() -> caughtByType(STATE, SECOND, messages(runtime).returning())).returning())));
        // But not one that is not of the type of the variable
        programs.add(new Program("for a type of no catch block, in the one of a lambda in another for an error", "second", () ->
            caughtByType(Error.class, FIRST, supplying(() -> caughtByType(STATE, SECOND, messages(runtime).returning())).returning())));
        programs.add(new Program("for a type of no catch block, in the one of a lambda in a lambda in another for an error", "second", () ->
            caughtByType(Error.class, FIRST, supplying(() ->
                supplying(() -> caughtByType(STATE, SECOND, messages(runtime).returning())).returning()).returning())));
        programs.add(new Program("next to variables with one", "first,second,second", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> supplying(() -> messages(first, second, state).returning()).returning()))));
        for (Program program : programs) {
            Class<?> type = define(program.definition("test.caught.ByType"));
            assertEquals(program.expected(), type.getMethod("run").invoke(type.getConstructor().newInstance()), program.name());
        }
    }

    /**
     * The programs: each in a method, and each in a lambda of the method.
     *
     * @return The programs
     */
    public static List<Program> programs() {
        List<Program> programs = new ArrayList<>();
        nestedCatches(programs);
        finallyBlocks(programs);
        lambdas(programs);
        names(programs);
        for (Program program : List.copyOf(programs)) {
            programs.add(new Program(program.name() + ", in a lambda", program.expected(), () -> supplying(program.body()).returning()));
        }
        return programs;
    }

    private static void nestedCatches(List<Program> programs) {
        programs.add(new Program("the outer exception of the same type", "first", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> messages(first).returning()))));
        programs.add(new Program("the outer exception of another type", "first", () ->
            caught(STATE, FIRST, first -> caught(ARGUMENT, SECOND, second -> messages(first).returning()))));
        programs.add(new Program("the outer exception of a supertype", "first,second", () ->
            StatementDef.doTry(failure(STATE, FIRST)).doCatch(RuntimeException.class, first ->
                caught(STATE, SECOND, second -> messages(first, second).returning()))));
        programs.add(new Program("the inner exception of the same type", "second", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> messages(second).returning()))));
        programs.add(new Program("both exceptions of the same type", "second,first", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> messages(second, first).returning()))));
        programs.add(new Program("three exceptions of the same type", "first,second,third", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> caught(STATE, THIRD, third ->
                messages(first, second, third).returning())))));
        programs.add(new Program("three exceptions, two of the same type", "first,second,third", () ->
            caught(STATE, FIRST, first -> caught(ARGUMENT, SECOND, second -> caught(STATE, THIRD, third ->
                messages(first, second, third).returning())))));
        programs.add(new Program("its own exception past a nested catch", "first", () ->
            caught(STATE, FIRST, first -> StatementDef.multi(
                caught(STATE, SECOND, second -> StatementDef.multi()), messages(first).returning()))));
        programs.add(new Program("its own exception before, in and past a nested catch", "first,first,second,first", () ->
            caught(STATE, FIRST, first -> logging(log -> StatementDef.multi(
                append(log, messages(first)),
                caught(STATE, SECOND, second -> append(log, messages(first, second))),
                append(log, messages(first)))))));
        programs.add(new Program("sibling catches, the first one runs", "first,second", () ->
            caught(STATE, FIRST, first -> StatementDef.doTry(failure(STATE, SECOND))
                .doCatch(STATE, second -> messages(first, second).returning())
                .doCatch(ARGUMENT, second -> messages(second, first).returning()))));
        programs.add(new Program("sibling catches, the second one runs", "second,first", () ->
            caught(STATE, FIRST, first -> StatementDef.doTry(failure(STATE, SECOND))
                .doCatch(ARGUMENT, second -> messages(first, second).returning())
                .doCatch(STATE, second -> messages(second, first).returning()))));
        programs.add(new Program("sibling catches, each with a nested one", "first,second", () ->
            StatementDef.doTry(failure(ARGUMENT, FIRST))
                .doCatch(STATE, first -> caught(STATE, SECOND, second -> messages(second, first).returning()))
                .doCatch(ARGUMENT, first -> caught(ARGUMENT, SECOND, second -> messages(first, second).returning()))));
        programs.add(new Program("the outer exception rethrown by the inner catch", "first", () ->
            StatementDef.doTry(caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> first.doThrow())))
                .doCatch(STATE, rethrown -> messages(rethrown).returning())));
        programs.add(new Program("the outer exception in the block of a switch expression", "first,second", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> ExpressionDef.constant(1).asExpressionSwitch(TypeDef.STRING,
                Map.of(ExpressionDef.constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.STRING,
                    messages(first, second).newLocal("read", ExpressionDef::returning))),
                ExpressionDef.constant("none")).returning()))));
    }

    private static void finallyBlocks(List<Program> programs) {
        programs.add(new Program("the outer exception in a finally block a return runs", "second,first", () ->
            caught(STATE, FIRST, first -> logging(log ->
                StatementDef.doTry(failure(STATE, SECOND))
                    .doCatch(STATE, second -> StatementDef.multi(append(log, messages(second)), log.returning()))
                    .doFinally(append(log, messages(first)))))));
        programs.add(new Program("the outer exception in a finally block with a catch of its own", "second,first,third", () ->
            caught(STATE, FIRST, first -> logging(log ->
                StatementDef.doTry(failure(STATE, SECOND))
                    .doCatch(STATE, second -> StatementDef.multi(append(log, messages(second)), log.returning()))
                    .doFinally(caught(STATE, THIRD, third -> append(log, messages(first, third))))))));
        programs.add(new Program("the outer exception in a finally block past a catch that completes", "second,first", () ->
            caught(STATE, FIRST, first -> logging(log ->
                StatementDef.doTry(failure(STATE, SECOND))
                    .doCatch(STATE, second -> append(log, messages(second)))
                    .doFinally(append(log, messages(first)))))));
    }

    private static void lambdas(List<Program> programs) {
        programs.add(new Program("a lambda that captures two exceptions of the same type", "second,first", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> supplying(() -> messages(second, first).returning()).returning()))));
        programs.add(new Program("a lambda that captures the outer of two exceptions of the same type", "first", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> supplying(() -> messages(first).returning()).returning()))));
        programs.add(new Program("a lambda that catches an exception of the same type", "first,second,first", () ->
            caught(STATE, FIRST, first -> supplying(() -> logging(log -> StatementDef.multi(
                caught(STATE, SECOND, second -> append(log, messages(first, second))), append(log, messages(first))))).returning())));
        programs.add(new Program("a lambda that catches an exception of another type", "first,second", () ->
            caught(STATE, FIRST, first -> supplying(() -> caught(ARGUMENT, SECOND, second -> messages(first, second).returning())).returning())));
        programs.add(new Program("lambdas in one another that each catch an exception", "third,first,second", () ->
            caught(STATE, FIRST, first -> supplying(() -> caught(STATE, SECOND, second ->
                supplying(() -> caught(STATE, THIRD, third -> messages(third, first, second).returning())).returning())).returning())));
        programs.add(new Program("a lambda in a lambda that captures past it", "second,first", () ->
            caught(STATE, FIRST, first -> caught(STATE, SECOND, second ->
                supplying(() -> supplying(() -> messages(second, first).returning()).returning()).returning()))));
    }

    /**
     * Variables with the names the source generators give a caught exception.
     */
    private static void names(List<Program> programs) {
        for (String name : List.of("e", "e0", "e1", "e2")) {
            programs.add(new Program("a local named " + name + " of the inner catch", "local,first,second", () ->
                caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> ExpressionDef.constant("local").newLocal(name, local ->
                    join(List.of(local, messageOf(first), messageOf(second))).returning())))));
            programs.add(new Program("a local named " + name + " around the catches", "local,first,second", () ->
                ExpressionDef.constant("local").newLocal(name, local -> caught(STATE, FIRST, first -> caught(STATE, SECOND, second ->
                    join(List.of(local, messageOf(first), messageOf(second))).returning())))));
            programs.add(new Program("a local named " + name + " of a lambda of the inner catch", "local,first,second", () ->
                caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> supplying(() ->
                    ExpressionDef.constant("local").newLocal(name, local ->
                        join(List.of(local, messageOf(first), messageOf(second))).returning())).returning()))));
            programs.add(new Program("a local named " + name + " of a lambda in a condition of the inner catch", "local", () ->
                caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> supplying(() ->
                    ExpressionDef.constant("").newLocal(name, local ->
                        join(List.of(local, messageOf(first), messageOf(second))).returning()))
                    .equalsStructurally(ExpressionDef.constant(",first,second"))
                    .doIfElse(ExpressionDef.constant("local").newLocal("e", ExpressionDef::returning), ExpressionDef.constant("none").returning())))));
            programs.add(new Program("a local named " + name + " of a switch expression of the inner catch", "local,first,second", () ->
                caught(STATE, FIRST, first -> caught(STATE, SECOND, second -> ExpressionDef.constant(1).asExpressionSwitch(TypeDef.STRING,
                    Map.of(ExpressionDef.constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.STRING,
                        ExpressionDef.constant("local").newLocal(name, local -> join(List.of(local, messageOf(first), messageOf(second))).returning()))),
                    ExpressionDef.constant("none")).returning()))));
            programs.add(new Program("a parameter named " + name + " of a lambda of the inner catch", "parameter,first,second", () ->
                caught(STATE, FIRST, first -> caught(STATE, SECOND, second ->
                    TypeDef.parameterized(Function.class, TypeDef.OBJECT, TypeDef.OBJECT).getLambda().implement(List.of(name), (self, p) ->
                        join(List.of(p.getFirst(), messageOf(first), messageOf(second))).returning())
                        .invoke(ExpressionDef.constant("parameter")).returning()))));
        }
    }

    /**
     * A try that throws an exception with the message, and its catch block.
     */
    private static StatementDef caught(Class<? extends Exception> type, String message,
                                       Function<VariableDef.ExceptionVar, StatementDef> block) {
        return StatementDef.doTry(failure(type, message)).doCatch(type, block);
    }

    /**
     * A try that throws an exception with the message, and its catch block, which declares no variable.
     */
    private static StatementDef caughtByType(Class<? extends Throwable> type, String message, StatementDef block) {
        return new StatementDef.Try(failure(type, message), List.of(new StatementDef.Try.Catch(ClassTypeDef.of(type), block)), null);
    }

    private static StatementDef failure(Class<? extends Throwable> type, String message) {
        return ClassTypeDef.of(type).instantiate(ExpressionDef.constant(message)).doThrow();
    }

    private static ExpressionDef messageOf(VariableDef exception) {
        return exception.invoke("getMessage", TypeDef.STRING);
    }

    private static ExpressionDef messages(VariableDef... exceptions) {
        return join(List.of(exceptions).stream().map(CaughtExceptionTck::messageOf).toList());
    }

    private static ExpressionDef join(List<? extends ExpressionDef> values) {
        ExpressionDef joined = ExpressionDef.constant("").stringConcat(values.getFirst());
        for (ExpressionDef value : values.subList(1, values.size())) {
            joined = joined.stringConcat(ExpressionDef.constant(",")).stringConcat(value);
        }
        return joined;
    }

    /**
     * A block with a log, which it returns: what a finally block appends past the return is in it too.
     */
    private static StatementDef logging(Function<VariableDef, StatementDef> block) {
        return BUILDER.instantiate().newLocal("log", log -> StatementDef.multi(block.apply(log), log.returning()));
    }

    private static StatementDef append(VariableDef log, ExpressionDef value) {
        return StatementDef.multi(
            log.invoke("length", TypeDef.Primitive.INT).compare(ExpressionDef.ComparisonOperation.OpType.GREATER_THAN, ExpressionDef.constant(0))
                .doIf(log.invoke("append", BUILDER, ExpressionDef.constant(","))),
            log.invoke("append", BUILDER, value));
    }

    private static ExpressionDef supplying(Supplier<StatementDef> body) {
        return TypeDef.parameterized(Supplier.class, TypeDef.OBJECT).getLambda().implement((self, ignored) -> body.get()).invoke();
    }

    /**
     * A program that returns the messages of the exceptions it reads.
     *
     * @param name     What it reads, and where
     * @param expected The text of what it returns
     * @param body     The body of the method
     * @since 2.3
     */
    public record Program(String name, String expected, Supplier<StatementDef> body) {

        /**
         * The program as a public class with a public method {@code Object run()}.
         *
         * @param className The name of the class
         * @return The definition
         */
        public ClassDef definition(String className) {
            return ClassDef.builder(className).addModifiers(Modifier.PUBLIC)
                .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.OBJECT)
                    .build((self, p) -> body.get())).build();
        }

        @Override
        public String toString() {
            return name;
        }
    }
}
