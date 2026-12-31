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
package io.micronaut.sourcegen.bytecode.jdk;

import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import java.lang.reflect.Method;
import java.net.URLDecoder;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * Models of the shapes the Java source generator wrote differently from the other backends: a conditional folded
 * before its conversion, a lambda of a loop condition capturing a local the loop assigns, a reference to a method
 * throwing a checked exception, a float constant beyond the float range, a constant typed as a supertype of its value,
 * whose literal has the type of the value, and a primitive conditional of a null.
 */
final class DiffJavaReview {

    private DiffJavaReview() {
    }

    static void generate(DiffModels m) {
        conditionals(m);
        loopConditionCapture(m);
        throwingReference(m);
        floatOverflow(m);
        supertypeConstants(m);
        nullResult(m);
    }

    private static void conditionals(DiffModels m) {
        ExpressionDef conditional = new ExpressionDef.IfElse(constant(true), constant(0.5), constant(0.7), TypeDef.Primitive.INT);
        m.add("java review loop over a converted constant conditional", INT, List.of(), (self, p) -> StatementDef.multi(
            new StatementDef.While(conditional.compare(OpType.EQUAL_TO, constant(0)), constant(1).returning()),
            constant(2).returning()));
    }

    private static void loopConditionCapture(DiffModels m) {
        ClassTypeDef supplier = ClassTypeDef.of(BooleanSupplier.class);
        m.add("java review lambda of a loop condition reads a local the loop assigns", INT, List.of(INT), (self, p) ->
            constant(0).newLocal("counter", counter -> StatementDef.multi(
                new StatementDef.While(
                    supplier.getLambda().implement((ls, lp) -> counter.compare(OpType.LESS_THAN, p.get(0)).returning())
                        .invoke("getAsBoolean", TypeDef.Primitive.BOOLEAN),
                    counter.assign(counter.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(1)))),
                counter.returning())), List.of(new Object[] {2}, new Object[] {0}, new Object[] {-1}));
    }

    private static void throwingReference(DiffModels m) {
        Method decode;
        try {
            decode = URLDecoder.class.getMethod("decode", String.class, String.class);
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
        ClassTypeDef function = TypeDef.parameterized(BiFunction.class, String.class, String.class, String.class);
        m.add("java review reference to a method throwing a checked exception", STRING, List.of(STRING), (self, p) ->
            function.staticMethodReference(ClassTypeDef.of(URLDecoder.class), MethodDef.of(decode))
                .invoke("apply", TypeDef.OBJECT, p.get(0), constant("UTF-8")).cast(TypeDef.STRING).returning());
    }

    private static void floatOverflow(DiffModels m) {
        m.add("java review float constant beyond the float range", FLOAT, List.of(), (self, p) ->
            new ExpressionDef.Constant(TypeDef.Primitive.FLOAT, -1e300).returning());
    }

    /**
     * Constants typed as an {@code Object} or a {@code Number}, which Java promotes with the other result of a
     * conditional, and whose literals have no members.
     */
    private static void supertypeConstants(DiffModels m) {
        for (Ty type : List.of(OBJECT, NUMBER)) {
            ExpressionDef five = new ExpressionDef.Constant(type.def(), 5);
            for (Object other : List.of(7, 2.5)) {
                String id = "java review " + type + " constants 5 and " + other;
                Function<VariableDef, ExpressionDef> value = flag -> flag.ifTrue(five, new ExpressionDef.Constant(type.def(), other));
                m.add(id + " returned", OBJECT, List.of(BOOLEAN), (self, p) -> value.apply(p.get(0)).returning());
                m.add(id + " hashCode", INT, List.of(BOOLEAN), (self, p) -> value.apply(p.get(0)).invokeHashCode().returning());
                m.add(id + " instanceof", BOOLEAN, List.of(BOOLEAN), (self, p) ->
                    value.apply(p.get(0)).instanceOf(ClassTypeDef.of(Integer.class)).returning());
                m.add(id + " compared", BOOLEAN, List.of(BOOLEAN), (self, p) ->
                    value.apply(p.get(0)).compare(OpType.EQUAL_TO, five).returning());
                m.add(id + " as long", LONG, List.of(BOOLEAN), (self, p) -> value.apply(p.get(0)).cast(TypeDef.Primitive.LONG).returning());
            }
        }
    }

    /**
     * A conditional typed as an {@code int} that unboxes a {@code null}: Java types one of an {@code int} and a
     * {@code null} as an {@code Integer}.
     */
    private static void nullResult(DiffModels m) {
        m.add("java review int conditional of null and 5 returned", OBJECT, List.of(BOOLEAN), (self, p) ->
            new ExpressionDef.IfElse(p.get(0).isTrue(), ExpressionDef.nullValue(), constant(5), TypeDef.Primitive.INT).returning());
    }
}
