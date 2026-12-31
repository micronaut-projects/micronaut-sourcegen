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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * Conditionals and switches whose results are of different types, which a source generator has to type as the model does
 * and not as its language infers it from the results.
 */
final class DiffConditionals {

    /** A flag that selects a result, one for a nested conditional, and the values the results read. */
    private static final List<Ty> PARAMETERS = List.of(BOOLEAN, BOOLEAN, INT, LONG, BYTE, SHORT, NUMBER);

    private static final List<Object[]> INPUTS = List.of(
        new Object[]{true, true, 7, 5L, (byte) 5, (short) 5, 2.5},
        new Object[]{true, false, 7, 5L, (byte) 5, (short) 5, 2.5},
        new Object[]{false, true, 7, 5L, (byte) 5, (short) 5, 5L},
        new Object[]{false, false, 8, 6L, (byte) 6, (short) 6, 5});

    private DiffConditionals() {
    }

    /** A result, as an expression of the parameters. */
    private interface Result extends Function<List<VariableDef.MethodParameter>, ExpressionDef> {
    }

    static void generate(DiffModels m) {
        integers(m);
        numbers(m);
        converted(m);
        nulls(m);
    }

    /** An int beside a long, a byte or a short, which is still boxed as an {@code Integer}. */
    static void integers(DiffModels m) {
        TypeDef integer = TypeDef.of(Integer.class);
        Map<String, Result> integers = new LinkedHashMap<>();
        integers.put("int 5", p -> constant(5));
        integers.put("int -5", p -> constant(-5));
        integers.put("Integer 5", p -> new ExpressionDef.Constant(integer, 5));
        integers.put("sum of ints", p -> constant(2).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)));
        integers.put("nested ints", p -> p.get(1).isTrue().doIfElse(constant(5), constant(7)));
        Map<String, Result> others = new LinkedHashMap<>();
        others.put("long 6", p -> constant(6L));
        others.put("long parameter", p -> p.get(3));
        others.put("byte parameter", p -> p.get(4));
        others.put("short parameter", p -> p.get(5));
        others.put("nested longs", p -> p.get(1).isTrue().doIfElse(constant(6L), p.get(3)));
        others.put("nested long or String", p -> p.get(1).isTrue().doIfElse(p.get(3), constant("abc")));
        integers.forEach((name, first) -> others.forEach((other, second) -> {
            uses(m, OBJECT, name + " or " + other, first, second);
            uses(m, OBJECT, other + " or " + name, second, first);
        }));
    }

    /** A number whose class is not known beside an int, which is no int, whose {@code intValue()} is the value itself. */
    static void numbers(DiffModels m) {
        Map<String, Result> numbers = new LinkedHashMap<>();
        numbers.put("int parameter", p -> p.get(2));
        numbers.put("int 5", p -> constant(5));
        numbers.put("long 6", p -> constant(6L));
        numbers.put("Number parameter", p -> p.get(6));
        numbers.forEach((name, first) -> numbers.forEach((other, second) -> {
            // Java calls no method on the int of two ints
            if (first != second && !(name.startsWith("int ") && other.startsWith("int "))) {
                uses(m, NUMBER, name + " or " + other, first, second);
            }
        }));
    }

    /** Ints converted to the long of the conditional or the switch. */
    static void converted(DiffModels m) {
        uses(m, LONG_W, "int 5 or int -5", p -> constant(5), p -> constant(-5));
        uses(m, LONG_W, "int 5 or int parameter", p -> constant(5), p -> p.get(2));
        uses(m, LONG_W, "int 5 or long 6", p -> constant(5), p -> constant(6L));
    }

    /** A null result, whose use throws or, as with the hash code of the bytecode writers, does not. */
    static void nulls(DiffModels m) {
        uses(m, OBJECT, "int 5 or null", p -> constant(5), p -> ExpressionDef.nullValue());
        uses(m, OBJECT, "null or nested int or long", p -> ExpressionDef.nullValue(),
            p -> p.get(1).isTrue().doIfElse(constant(5), p.get(3)));
        for (Map.Entry<String, Result> shape : shapes(STRING.def(), p -> constant("abc"), p -> ExpressionDef.nullValue()).entrySet()) {
            String id = shape.getKey() + " String of abc or null ";
            m.add(id + "length", INT, PARAMETERS, (self, p) ->
                shape.getValue().apply(p).invoke("length", TypeDef.Primitive.INT).returning(), INPUTS);
            m.add(id + "trim", STRING, PARAMETERS, (self, p) ->
                shape.getValue().apply(p).invoke("trim", TypeDef.STRING).returning(), INPUTS);
        }
    }

    private static void uses(DiffModels m, Ty type, String results, Result first, Result second) {
        for (Map.Entry<String, Result> shape : shapes(type.def(), first, second).entrySet()) {
            Result value = shape.getValue();
            String id = shape.getKey() + " " + type + " of " + results + " ";
            m.add(id + "getClass", OBJECT, PARAMETERS, (self, p) -> value.apply(p).invokeGetClass().returning(), INPUTS);
            m.add(id + "getClass call", OBJECT, PARAMETERS, (self, p) ->
                value.apply(p).invoke("getClass", TypeDef.CLASS).returning(), INPUTS);
            m.add(id + "equals 5", BOOLEAN, PARAMETERS, (self, p) ->
                value.apply(p).equalsStructurally(new ExpressionDef.Constant(TypeDef.OBJECT, 5)).returning(), INPUTS);
            if (type != LONG_W) {
                // Java does not check a Long against an Integer
                m.add(id + "instanceof Integer", BOOLEAN, PARAMETERS, (self, p) ->
                    value.apply(p).instanceOf(ClassTypeDef.of(Integer.class)).returning(), INPUTS);
            }
            if (type != OBJECT) {
                m.add(id + "intValue", INT, PARAMETERS, (self, p) ->
                    value.apply(p).invoke("intValue", TypeDef.Primitive.INT).returning(), INPUTS);
                m.add(id + "longValue", LONG, PARAMETERS, (self, p) ->
                    value.apply(p).invoke("longValue", TypeDef.Primitive.LONG).returning(), INPUTS);
            }
        }
    }

    /** The expressions that select the first result where the flag is true, and the second one otherwise. */
    private static Map<String, Result> shapes(TypeDef type, Result first, Result second) {
        ExpressionDef.Constant one = constant(1);
        Result key = p -> p.get(0).isTrue().doIfElse(one, constant(2));
        Map<String, Result> shapes = new LinkedHashMap<>();
        shapes.put("conditional", p -> new ExpressionDef.IfElse(p.get(0).isTrue(), first.apply(p), second.apply(p), type));
        shapes.put("switch", p -> key.apply(p).asExpressionSwitch(type, Map.of(one, first.apply(p)), second.apply(p)));
        shapes.put("yield", p -> key.apply(p).asExpressionSwitch(type,
            Map.of(one, new ExpressionDef.SwitchYieldCase(type, first.apply(p).returning())), second.apply(p)));
        // Both results are returned by the case that yields, which the last input alone does not select
        shapes.put("early yield", p -> p.get(2).asExpressionSwitch(type,
            Map.of(constant(7), new ExpressionDef.SwitchYieldCase(type, StatementDef.multi(
                p.get(0).isTrue().doIf(first.apply(p).returning()), second.apply(p).returning()))), second.apply(p)));
        return shapes;
    }
}
