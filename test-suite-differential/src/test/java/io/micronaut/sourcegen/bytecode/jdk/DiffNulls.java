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

import io.micronaut.sourcegen.bytecode.jdk.DiffArguments.Expression;
import io.micronaut.sourcegen.bytecode.jdk.DiffArguments.Values;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BinaryOperator;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;
import static io.micronaut.sourcegen.model.ExpressionDef.nullValue;

/**
 * Values that can be null: the results of a conditional or a switch of several types, passed to a method that takes null,
 * and what a method is called on, whose arguments are evaluated before the call throws.
 */
final class DiffNulls {

    private static final TypeDef INTEGER = TypeDef.of(Integer.class);
    private static final TypeDef LONG = TypeDef.of(Long.class);
    private static final TypeDef NUMBER = TypeDef.of(Number.class);
    private static final TypeDef STRINGS = TypeDef.parameterized(List.class, String.class);
    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(DiffOverloads.class);
    private static final List<TypeDef> OBJECT = List.of(TypeDef.OBJECT);
    private static final DiffArguments.Context ALONE = (values, call) -> call.apply(values).returning();

    private DiffNulls() {
    }

    /** A value of two results, of the type it has where the results differ. */
    private interface Composition {
        ExpressionDef of(Values values, ExpressionDef first, ExpressionDef second, TypeDef type);
    }

    static void generate(DiffModels m) {
        List<Object[]> inputs = inputs();
        arguments().forEach((name, argument) -> calls(argument).forEach((call, called) ->
            DiffArguments.added(m, name + " to " + call, TypeDef.OBJECT, inputs, ALONE, called)));
        receivers().forEach((name, receiver) -> receiver.forEach((argument, call) ->
            DiffArguments.added(m, "of a call on " + name + ", " + argument, TypeDef.OBJECT, inputs, ALONE, call)));
    }

    /** The integer and the long, or none, and a value that is a string or makes a cast to one fail. */
    private static List<Object[]> inputs() {
        List<Object[]> inputs = new ArrayList<>();
        for (boolean flag : new boolean[]{true, false}) {
            for (Object value : new Object[]{"a", 5}) {
                inputs.add(new Object[]{flag, value, 7, 8L});
                inputs.add(new Object[]{flag, value, null, null});
            }
        }
        return inputs;
    }

    private static Map<String, Composition> compositions() {
        Map<String, Composition> compositions = new LinkedHashMap<>();
        compositions.put("conditional", (v, first, second, type) -> new ExpressionDef.IfElse(v.flag().isTrue(), first, second, type));
        compositions.put("switch", (v, first, second, type) -> v.flag().asExpressionSwitch(type, Map.of(ExpressionDef.trueValue(), first), second));
        compositions.put("case that yields early", (v, first, second, type) -> constant(1).asExpressionSwitch(type,
            Map.of(constant(1), new ExpressionDef.SwitchYieldCase(type, StatementDef.multi(
                v.flag().isTrue().doIf(first.returning()), second.returning()))), second));
        return compositions;
    }

    private static Map<String, Expression> arguments() {
        Map<String, Expression> arguments = new LinkedHashMap<>();
        compositions().forEach((name, composition) -> {
            BinaryOperator<Expression> objects = (first, second) -> v -> composition.of(v, first.apply(v), second.apply(v), TypeDef.OBJECT);
            BinaryOperator<Expression> numbers = (first, second) -> v -> composition.of(v, first.apply(v), second.apply(v), NUMBER);
            arguments.put(name + " of a string and a Long", objects.apply(v -> constant("a"), Values::aLong));
            arguments.put(name + " of an int and a Long", objects.apply(v -> constant(5), Values::aLong));
            arguments.put(name + " of an Integer and a Long", objects.apply(Values::integer, Values::aLong));
            arguments.put(name + " of a long and a Long", objects.apply(v -> constant(6L), Values::aLong));
            if (!name.startsWith("case")) {
                // The Java generator yields the null of the box from a case of an int
                arguments.put(name + " of an int, of an Integer", v -> composition.of(v, v.integer(), constant(5), TypeDef.Primitive.INT));
            }
            arguments.put(name + " of numbers", numbers.apply(v -> constant(6L), Values::integer));
            arguments.put(name + " of numbers cast to Object", v -> numbers.apply(v2 -> constant(6L), Values::integer).apply(v).cast(TypeDef.OBJECT));
            compositions().forEach((inner, nested) -> {
                Expression integerOrNull = v -> new ExpressionDef.IfElse(v.integer().isNull(), nullValue(), constant(5), NUMBER);
                Expression integerOrLong = v -> nested.of(v, v.integer(), constant(6L), NUMBER);
                arguments.put(name + " of numbers, one of an int " + inner, numbers.apply(
                    v -> nested.of(v, v.integer(), constant(5), TypeDef.Primitive.INT), Values::aLong));
                arguments.put(name + " of numbers, one of a " + inner, numbers.apply(integerOrLong, v -> constant(2.5)));
                arguments.put(name + " of numbers, one of a " + inner + " that results in null", numbers.apply(
                    v -> nested.of(v, integerOrNull.apply(v), constant(6L), NUMBER), v -> constant(2.5)));
            });
        });
        arguments.put("case that yields a local", v -> v.flag().asExpressionSwitch(TypeDef.OBJECT, Map.of(ExpressionDef.trueValue(),
            new ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, v.integer().newLocal("local", ExpressionDef::returning))), constant("a")));
        return arguments;
    }

    /** Calls that take null, of methods whose results Kotlin does not know the type of, or that name no variable. */
    private static Map<String, Expression> calls(Expression argument) {
        ClassTypeDef optional = ClassTypeDef.of(Optional.class);
        Map<String, Expression> calls = new LinkedHashMap<>();
        calls.put("a method", v -> ClassTypeDef.of(Objects.class).invokeStatic("toString", OBJECT, TypeDef.STRING, argument.apply(v)));
        calls.put("a method that takes a number", v -> OVERLOADS.invokeStatic("number", List.of(NUMBER), TypeDef.STRING, argument.apply(v).cast(NUMBER)));
        calls.put("a method overloaded for boxes", v -> OVERLOADS.invokeStatic("boxes", OBJECT, TypeDef.STRING, argument.apply(v)));
        calls.put("a method of a variable", v -> OVERLOADS.invokeStatic("variable", OBJECT, TypeDef.STRING, argument.apply(v)));
        calls.put("a method of a variable of numbers", v -> OVERLOADS.invokeStatic("bounded", List.of(NUMBER), TypeDef.STRING, argument.apply(v).cast(NUMBER)));
        calls.put("a constructor", v -> OVERLOADS.instantiate(OBJECT, argument.apply(v)).invoke("constructor", TypeDef.STRING));
        calls.put("an optional", v -> optional.invokeStatic("ofNullable", OBJECT, optional, argument.apply(v)).invoke("toString", TypeDef.STRING));
        return calls;
    }

    /** Calls on a value that can be null, by argument: one that fails otherwise than the call does. */
    private static Map<String, Map<String, Expression>> receivers() {
        Map<String, Expression> strings = new LinkedHashMap<>();
        compositions().forEach((name, composition) -> {
            strings.put(name + " of a string or null", v -> composition.of(v, constant("a"), nullValue(), TypeDef.STRING));
            strings.put("cast " + name + " of a string or null", v -> composition.of(v, nullValue(), constant("a"), TypeDef.OBJECT).cast(TypeDef.STRING));
        });
        Map<String, Expression> arguments = new LinkedHashMap<>();
        arguments.put("whose argument is a cast", v -> v.value().cast(TypeDef.STRING));
        arguments.put("whose argument is a call", v -> ClassTypeDef.of(String.class).invokeStatic("valueOf", List.of(TypeDef.Primitive.INT), TypeDef.STRING,
            ClassTypeDef.of(Integer.class).invokeStatic("parseInt", List.of(TypeDef.STRING), TypeDef.Primitive.INT, v.value().invoke("toString", TypeDef.STRING))));
        arguments.put("whose argument is a constant", v -> constant("b"));
        Map<String, Map<String, Expression>> receivers = new LinkedHashMap<>();
        strings.forEach((name, string) -> {
            Map<String, Expression> calls = new LinkedHashMap<>();
            arguments.forEach((argument, value) -> calls.put(argument, v -> string.apply(v).invoke("concat", TypeDef.STRING, value.apply(v))));
            receivers.put(name, calls);
        });
        boxes().forEach((name, box) -> {
            Map<String, Expression> calls = new LinkedHashMap<>();
            calls.put("whose argument is a cast", v -> asString(TypeDef.Primitive.INT, box.apply(v).invoke("compareTo", List.of(INTEGER), TypeDef.Primitive.INT,
                List.of(v.value().cast(INTEGER)))));
            calls.put("whose argument is a quotient", v -> asString(TypeDef.Primitive.INT, box.apply(v).invoke("compareTo", List.of(INTEGER), TypeDef.Primitive.INT,
                List.of(constant(1).math(ExpressionDef.MathBinaryOperation.OpType.DIVISION, new ExpressionDef.IfElse(v.flag().isTrue(), constant(0), constant(1), TypeDef.Primitive.INT)).cast(INTEGER)))));
            calls.put("whose argument is compared", v -> asString(TypeDef.Primitive.BOOLEAN, box.apply(v).invoke("equals", OBJECT, TypeDef.Primitive.BOOLEAN,
                List.of(v.value().cast(INTEGER)))));
            receivers.put(name, calls);
        });
        receivers.put("a list or null", Map.of("whose argument is a cast", v -> asString(TypeDef.Primitive.BOOLEAN,
            new ExpressionDef.IfElse(v.flag().isTrue(), OVERLOADS.invokeStatic("strings", STRINGS), nullValue(), STRINGS)
                .invoke("add", OBJECT, TypeDef.Primitive.BOOLEAN, List.of(v.value().cast(TypeDef.STRING))))));
        return receivers;
    }

    private static Map<String, Expression> boxes() {
        Map<String, Expression> boxes = new LinkedHashMap<>();
        boxes.put("an Integer", Values::integer);
        compositions().forEach((name, composition) -> boxes.put(name + " of Integers", v -> composition.of(v, v.integer(), constant(5), INTEGER)));
        return boxes;
    }

    private static ExpressionDef asString(TypeDef type, ExpressionDef value) {
        return ClassTypeDef.of(String.class).invokeStatic("valueOf", List.of(type), TypeDef.STRING, value);
    }
}
