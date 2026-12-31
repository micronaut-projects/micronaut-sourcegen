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

import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;
import static io.micronaut.sourcegen.model.ExpressionDef.nullValue;

/**
 * The arguments of a call that a check, a cast or a conditional tells the type of, which a source generator has to pass to
 * the method the model calls, and as the values the model makes of them.
 */
final class DiffArguments {

    private static final TypeDef INTEGER = TypeDef.of(Integer.class);
    private static final TypeDef LONG = TypeDef.of(Long.class);
    private static final TypeDef LIST = TypeDef.of(List.class);
    private static final ClassTypeDef OVERLOADS = ClassTypeDef.of(DiffOverloads.class);
    private static final Class<?>[] TYPES = {boolean.class, Object.class, Integer.class, Long.class};
    private static final List<Object[]> INPUTS = inputs();

    private DiffArguments() {
    }

    /** The parameters of a model, and a final field that holds the value of the second. */
    private record Values(ExpressionDef flag, ExpressionDef value, ExpressionDef integer, ExpressionDef aLong, ExpressionDef held) {
    }

    /** An argument, or a call of one. */
    private interface Expression extends Function<Values, ExpressionDef> {
    }

    /** The statement that returns a call, after it told the type of a value. */
    private interface Context {
        StatementDef of(Values values, Expression call);
    }

    private static List<Object[]> inputs() {
        List<Object[]> inputs = new ArrayList<>();
        for (boolean flag : new boolean[]{true, false}) {
            for (Object value : List.of(5, 6L, "a")) {
                inputs.add(new Object[]{flag, value, 7, 8L});
            }
        }
        return inputs;
    }

    static void generate(DiffModels m) {
        Context alone = (values, call) -> call.apply(values).returning();
        nullOrOneType().forEach((name, argument) -> overloads(m, name, alone, argument));
        for (Class<?> cls : List.of(Integer.class, Long.class, String.class)) {
            contexts(cls).forEach((context, body) -> checkedValues().forEach((name, argument) ->
                overloads(m, name + ", " + context + " " + cls.getSimpleName(), body, argument)));
        }
        inferred(m);
    }

    private static ExpressionDef either(ExpressionDef flag, ExpressionDef first, ExpressionDef second) {
        return new ExpressionDef.IfElse(flag.isTrue(), first, second, TypeDef.OBJECT);
    }

    /** Values that are null or of one type, which a source language knows them as. */
    private static Map<String, Expression> nullOrOneType() {
        Map<String, Expression> results = new LinkedHashMap<>();
        results.put("int", v -> constant(5));
        results.put("Integer", v -> new ExpressionDef.Constant(INTEGER, 5));
        results.put("long", v -> constant(6L));
        results.put("Integer parameter", Values::integer);
        results.put("Long parameter", Values::aLong);
        results.put("String", v -> constant("a"));
        Map<String, Expression> arguments = new LinkedHashMap<>();
        results.forEach((name, result) -> {
            arguments.put(name + " or null", v -> either(v.flag, result.apply(v), nullValue()));
            arguments.put("null or " + name, v -> either(v.flag, nullValue(), result.apply(v)));
            arguments.put(name + " or null, cast", v -> v.flag.isTrue().doIfElse(result.apply(v), nullValue()).cast(TypeDef.OBJECT));
            arguments.put("switch of " + name + " or null", v -> v.flag.asExpressionSwitch(TypeDef.OBJECT,
                Map.of(ExpressionDef.trueValue(), result.apply(v)), nullValue()));
            arguments.put("case that yields null or " + name, v -> constant(1).asExpressionSwitch(TypeDef.OBJECT,
                Map.of(constant(1), new ExpressionDef.SwitchYieldCase(TypeDef.OBJECT, StatementDef.multi(
                    v.flag.isTrue().doIf(nullValue().returning()), result.apply(v).returning()))), result.apply(v)));
        });
        return arguments;
    }

    /** The places that tell the type of a value. */
    private static Map<String, Context> contexts(Class<?> cls) {
        ClassTypeDef type = ClassTypeDef.of(cls);
        Map<String, Context> contexts = new LinkedHashMap<>();
        contexts.put("checked to be a", (v, call) -> StatementDef.multi(
            v.value.instanceOf(type).and(v.held.instanceOf(type)).isFalse().doIf(constant("other").returning()), call.apply(v).returning()));
        contexts.put("cast to", (v, call) -> v.value.cast(type).newLocal("first", first ->
            v.held.cast(type).newLocal("second", second -> call.apply(v).returning())));
        return contexts;
    }

    private static Map<String, Expression> checkedValues() {
        Map<String, Expression> arguments = new LinkedHashMap<>();
        arguments.put("parameter", Values::value);
        arguments.put("field", Values::held);
        arguments.put("field cast to Object", v -> v.held.cast(TypeDef.OBJECT));
        arguments.put("field or null", v -> either(v.flag, v.held, nullValue()));
        arguments.put("null or parameter", v -> either(v.flag, nullValue(), v.value));
        arguments.put("field or parameter", v -> either(v.flag, v.held, v.value));
        return arguments;
    }

    /** An argument of the methods and constructors that take an {@code Object} and have overloads that take the box. */
    private static void overloads(DiffModels m, String name, Context context, Expression argument) {
        List<TypeDef> object = List.of(TypeDef.OBJECT);
        added(m, name + " to a method overloaded for boxes", context, v -> OVERLOADS.invokeStatic("boxes", object, TypeDef.STRING, argument.apply(v)));
        added(m, name + " to a method overloaded for primitives", context, v -> OVERLOADS.invokeStatic("primitives", object, TypeDef.STRING, argument.apply(v)));
        added(m, name + " to a constructor", context, v -> OVERLOADS.instantiate(object, argument.apply(v)).invoke("constructor", TypeDef.STRING));
        added(m, name + " as a second argument", context, v -> OVERLOADS.instantiate(object, constant("a"))
            .invoke("second", List.of(TypeDef.Primitive.INT, TypeDef.OBJECT), TypeDef.STRING, List.of(constant(1), argument.apply(v))));
    }

    /** Two values one type is inferred of, an integer and a number of another type. */
    private static void inferred(DiffModels m) {
        Map<String, Expression> integers = new LinkedHashMap<>();
        integers.put("int", v -> constant(5));
        integers.put("Integer", v -> new ExpressionDef.Constant(INTEGER, 5));
        integers.put("Integer typed Object", v -> new ExpressionDef.Constant(TypeDef.OBJECT, 5));
        integers.put("sum", v -> constant(5).math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, constant(3)));
        integers.put("Integer parameter", Values::integer);
        integers.put("conditional of ints", v -> either(v.flag, constant(5), constant(7)));
        integers.put("conditional of an int or null", v -> either(v.flag, constant(5), nullValue()));
        Map<String, Expression> others = new LinkedHashMap<>();
        others.put("long", v -> constant(6L));
        others.put("Long", v -> new ExpressionDef.Constant(LONG, 6L));
        others.put("byte", v -> ExpressionDef.primitiveConstant((byte) 6));
        others.put("Long parameter", Values::aLong);
        others.put("value cast to Long", v -> v.value.cast(LONG));
        others.put("conditional of longs", v -> either(v.flag, constant(6L), v.aLong));
        others.put("conditional of a long or null", v -> either(v.flag, constant(6L), nullValue()));
        others.put("double", v -> constant(2.5));
        others.put("String", v -> constant("a"));
        Context alone = (values, call) -> call.apply(values).returning();
        Context checked = contexts(Long.class).get("checked to be a");
        integers.forEach((name, integer) -> {
            others.forEach((other, second) -> inferred(m, name + " and " + other, alone, integer, second));
            inferred(m, name + " and checked field", checked, integer, Values::held);
            inferred(m, name + " and checked parameter", checked, integer, Values::value);
        });
    }

    private static void inferred(DiffModels m, String name, Context context, Expression first, Expression second) {
        List<TypeDef> objects = List.of(TypeDef.OBJECT, TypeDef.OBJECT);
        added(m, name + " to one type variable", context, v -> OVERLOADS.invokeStatic("same", objects, TypeDef.STRING, first.apply(v), second.apply(v)));
        added(m, name + " to one type variable, swapped", context, v -> OVERLOADS.invokeStatic("same", objects, TypeDef.STRING, second.apply(v), first.apply(v)));
        added(m, name + " in a list", context, v -> OVERLOADS.invokeStatic("elements", List.of(LIST), TypeDef.STRING,
            ClassTypeDef.of(List.class).invokeStatic("of", objects, LIST, first.apply(v), second.apply(v))));
    }

    /** A model of a class with a final field, whose method returns the call for an instance that holds the value. */
    private static void added(DiffModels m, String id, Context context, Expression call) {
        String name = m.nextName();
        ClassTypeDef type = ClassTypeDef.of(name);
        FieldDef held = FieldDef.builder("held", TypeDef.OBJECT).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build();
        MethodDef run = MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
            .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("value", TypeDef.OBJECT)
            .addParameter("integer", INTEGER).addParameter("aLong", LONG)
            .build((self, p) -> type.instantiate(List.of(TypeDef.OBJECT), p.get(1)).newLocal("holder", holder ->
                context.of(new Values(p.get(0), p.get(1), p.get(2), p.get(3), holder.field(held)), call)));
        m.addClass("argument " + id, ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).build((self, p) -> self.field(held).assign(constant("none"))))
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("held", TypeDef.OBJECT)
                .build((self, p) -> self.field(held).assign(p.get(0))))
            .addMethod(run), TYPES, INPUTS);
    }
}
