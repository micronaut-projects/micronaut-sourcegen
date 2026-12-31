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
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * The structural equality of references that a check, a cast or a conditional tells the type of, which a source generator
 * has to compare as {@code Objects.equals} does and not as numbers of the type its language then knows.
 */
final class DiffEqualities {

    /** The two values, one of each box, and a flag. */
    private static final List<Ty> PARAMETERS = List.of(OBJECT, OBJECT, INTEGER, LONG_W, DOUBLE_W, BOOLEAN);

    private static final List<Object[]> INPUTS = inputs();

    private DiffEqualities() {
    }

    /** An operand, as an expression of the parameters. */
    private interface Operand extends Function<List<VariableDef.MethodParameter>, ExpressionDef> {
    }

    /** A comparison, as a condition of the parameters. */
    private interface Comparison extends Function<List<VariableDef.MethodParameter>, ExpressionDef.ConditionExpressionDef> {
    }

    /** The statement that returns a comparison, after it told the types of the values. */
    private interface Context {
        StatementDef of(List<VariableDef.MethodParameter> p, Comparison comparison);
    }

    private static List<Object[]> inputs() {
        List<Object[]> inputs = new ArrayList<>();
        for (Object value : List.of(5, 5L, Double.NaN, 0.0, "a")) {
            inputs.add(new Object[]{value, value, 5, 5L, Double.NaN, true});
        }
        inputs.add(new Object[]{0.0, -0.0, 5, 6L, -0.0, false});
        inputs.add(new Object[]{5L, 5, 6, 5L, 0.0, false});
        return inputs;
    }

    static void generate(DiffModels m) {
        for (Class<?> type : List.of(Integer.class, Long.class, Double.class, String.class)) {
            contexts(type).forEach((context, body) -> comparisons(m, context + " " + type.getSimpleName() + ", ", body));
        }
        casts(m);
    }

    /** The places that tell the type of the values. */
    private static Map<String, Context> contexts(Class<?> cls) {
        ClassTypeDef type = ClassTypeDef.of(cls);
        Map<String, Context> contexts = new LinkedHashMap<>();
        contexts.put("checked", (p, comparison) ->
            p.get(0).instanceOf(type).and(comparison.apply(p).isTrue()).returning());
        contexts.put("both checked", (p, comparison) ->
            p.get(0).instanceOf(type).and(p.get(1).instanceOf(type).and(comparison.apply(p).isTrue())).returning());
        contexts.put("checked before", (p, comparison) -> StatementDef.multi(
            p.get(0).instanceOf(type).isFalse().doIf(constant(false).returning()), comparison.apply(p).returning()));
        contexts.put("cast before", (p, comparison) ->
            p.get(0).cast(type).newLocal("before", before -> comparison.apply(p).returning()));
        return contexts;
    }

    private static void comparisons(DiffModels m, String context, Context body) {
        ExpressionDef five = new ExpressionDef.Constant(TypeDef.of(Integer.class), 5);
        ExpressionDef nan = new ExpressionDef.Constant(TypeDef.of(Double.class), Double.NaN);
        Map<String, Operand> others = new LinkedHashMap<>();
        others.put("other", p -> p.get(1));
        others.put("itself", p -> p.get(0));
        others.put("Integer", p -> p.get(2));
        others.put("Long", p -> p.get(3));
        others.put("Double", p -> p.get(4));
        others.put("Integer 5", p -> five);
        others.put("Double NaN", p -> nan);
        others.put("String a", p -> constant("a"));
        others.forEach((name, other) -> {
            compared(m, context + "value and " + name, body, p -> p.get(0), other);
            compared(m, context + "conditional and " + name, body, p -> either(p, p.get(0), p.get(1)), other);
        });
    }

    /** A cast of an operand, which is still checked, and a conditional whose results are all of one type. */
    private static void casts(DiffModels m) {
        Context alone = (p, comparison) -> comparison.apply(p).returning();
        Map<String, Operand> operands = new LinkedHashMap<>();
        for (Class<?> type : List.of(Integer.class, Long.class, Double.class, String.class)) {
            operands.put("cast to " + type.getSimpleName(), p -> p.get(0).cast(TypeDef.of(type)));
            operands.put("other cast to " + type.getSimpleName(), p -> p.get(1).cast(TypeDef.of(type)));
        }
        operands.put("Integer 5", p -> new ExpressionDef.Constant(TypeDef.of(Integer.class), 5));
        operands.put("conditional of Longs", p -> either(p, p.get(3), new ExpressionDef.Constant(TypeDef.of(Long.class), 6L)));
        operands.put("conditional of Doubles", p -> either(p, p.get(4), new ExpressionDef.Constant(TypeDef.of(Double.class), 0.0)));
        operands.put("conditional of doubles", p -> either(p, constant(Double.NaN), constant(0.0)));
        operands.put("conditional of a Double or null", p -> either(p, p.get(4), ExpressionDef.nullValue()));
        operands.put("conditional of a Long it checks or null", p -> new ExpressionDef.IfElse(
            p.get(0).instanceOf(ClassTypeDef.of(Long.class)), p.get(0), ExpressionDef.nullValue(), TypeDef.OBJECT));
        operands.put("conditional of Integers", p -> either(p, p.get(2), new ExpressionDef.Constant(TypeDef.of(Integer.class), 6)));
        operands.forEach((name, operand) -> operands.forEach((other, second) ->
            compared(m, name + " and " + other, alone, operand, second)));
    }

    private static ExpressionDef either(List<VariableDef.MethodParameter> p, ExpressionDef first, ExpressionDef second) {
        return new ExpressionDef.IfElse(p.get(5).isTrue(), first, second, TypeDef.OBJECT);
    }

    private static void compared(DiffModels m, String id, Context body, Operand first, Operand second) {
        m.add("equality of " + id, BOOLEAN, PARAMETERS, (self, p) ->
            body.of(p, q -> first.apply(q).equalsStructurally(second.apply(q))), INPUTS);
        m.add("equality of " + id + ", swapped and negated", BOOLEAN, PARAMETERS, (self, p) ->
            body.of(p, q -> second.apply(q).notEqualsStructurally(first.apply(q))), INPUTS);
    }
}
