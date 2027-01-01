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
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.ExpressionDef.ComparisonOperation.OpType;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.VariableDef;

import javax.lang.model.element.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.stream.Stream;

import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * Models of {@code Comparable} and {@code Cloneable}, which a source language may map to types of its own: texts, boxes, constants and
 * arrays written to them, methods that have them in their signatures, and classes that implement them.
 */
final class DiffComparables {

    private static final ClassTypeDef COMPARABLE = ClassTypeDef.of(Comparable.class);
    private static final ClassTypeDef CLONEABLE = ClassTypeDef.of(Cloneable.class);
    private static final TypeDef LONG = TypeDef.of(Long.class);
    private static final Class<?>[] TYPES = {boolean.class, Object.class, Integer.class, Long.class};
    private static final List<Object[]> INPUTS = List.of(new Object[]{true, "ab", 7, 8L}, new Object[]{false, "b", 9, 10L});

    private DiffComparables() {
    }

    static void generate(DiffModels m) {
        uses().forEach((name, use) -> {
            values().forEach((value, expression) -> written(m, value + " written to a Comparable " + name, COMPARABLE, use, expression));
            written(m, "Long written to a Comparable of it " + name, comparableOf(LONG), use, Values::aLong);
            written(m, "constant written to a Comparable of it " + name, comparableOf(LONG), use, v -> new ExpressionDef.Constant(LONG, 5L));
            written(m, "array written to a Cloneable " + name, CLONEABLE, use, v -> TypeDef.STRING.array().instantiate(constant("a")));
            written(m, "array of a primitive written to a Cloneable " + name, CLONEABLE, use, v -> TypeDef.Primitive.INT.array().instantiate(constant(5)));
        });
        for (TypeDef argument : List.of(TypeDef.STRING, TypeDef.wildcard(), TypeDef.wildcardSubtypeOf(TypeDef.of(CharSequence.class)), TypeDef.wildcardSupertypeOf(TypeDef.STRING))) {
            TypeDef type = comparableOf(argument);
            written(m, "parameter of " + type, type, uses().get("argument"), v -> v.value().cast(type));
        }
        TypeDef number = comparableOf(TypeDef.wildcardSubtypeOf(TypeDef.of(Number.class)));
        for (String use : List.of("result", "local", "field", "argument", "element")) {
            written(m, "Integer written to a Comparable of some number " + use, number, uses().get(use), Values::integer);
        }
        for (String use : List.of("result", "local", "field", "argument", "switch", "switch of a case that yields early")) {
            generics(number).forEach((name, value) -> written(m, name + " of a Comparable of some number " + use, value.type(), uses().get(use), value.expression()));
        }
        constructed(m, number);
        bounded(m);
        compared(m);
        nullable(m);
        for (Modifier visibility : List.of(Modifier.PUBLIC, Modifier.PROTECTED)) {
            for (boolean own : new boolean[]{true, false}) {
                for (boolean overrides : new boolean[]{true, false}) {
                    cloned(m, visibility, own, overrides);
                }
            }
        }
        for (TypeDef returned : List.of(TypeDef.OBJECT, TypeDef.OBJECT.makeNullable(), TypeDef.STRING.makeNullable())) {
            clonedToNull(m, returned);
        }
    }

    private static TypeDef comparableOf(TypeDef type) {
        return TypeDef.parameterized(COMPARABLE, type);
    }

    private static Map<String, Expression> values() {
        Map<String, Expression> values = new LinkedHashMap<>();
        values.put("String", v -> v.value().cast(TypeDef.STRING));
        values.put("Integer", Values::integer);
        values.put("Comparable", v -> v.value().cast(COMPARABLE));
        values.put("String constant", v -> constant("a"));
        values.put("int constant", v -> constant(5));
        values.put("constant typed Comparable", v -> new ExpressionDef.Constant(COMPARABLE, 5L));
        return values;
    }

    /** Values of a generic type, whose type argument a call or a class can be given by the type it is written to alone. */
    private static Map<String, Generic> generics(TypeDef argument) {
        TypeDef lists = TypeDef.parameterized(ClassTypeDef.of(List.class), argument);
        TypeDef maps = TypeDef.parameterized(ClassTypeDef.of(Map.class), TypeDef.STRING, argument);
        TypeDef optionals = TypeDef.parameterized(ClassTypeDef.of(Optional.class), argument);
        TypeDef streams = TypeDef.parameterized(ClassTypeDef.of(Stream.class), argument);
        Map<String, Generic> generics = new LinkedHashMap<>();
        generics.put("empty list", new Generic(lists, v -> ClassTypeDef.of(Collections.class).invokeStatic("emptyList", lists)));
        generics.put("empty map", new Generic(maps, v -> ClassTypeDef.of(Collections.class).invokeStatic("emptyMap", maps)));
        generics.put("new list", new Generic(lists, v -> TypeDef.parameterized(ClassTypeDef.of(ArrayList.class), argument).instantiate()));
        generics.put("new raw list", new Generic(lists, v -> ClassTypeDef.of(ArrayList.class).instantiate()));
        generics.put("first of a stream", new Generic(optionals, v -> ClassTypeDef.of(Stream.class).invokeStatic("of", List.of(TypeDef.OBJECT), streams, v.integer())
            .invoke("findFirst", optionals)));
        generics.put("other of an empty optional", new Generic(argument, v -> ClassTypeDef.of(Optional.class).invokeStatic("empty", optionals)
            .invoke("orElse", List.of(TypeDef.OBJECT), argument, List.of(v.integer()))));
        return generics;
    }

    /**
     * A value of a generic type.
     *
     * @param type       The type
     * @param expression The value
     */
    private record Generic(TypeDef type, Expression expression) {
    }

    /** How a value is written to a type. */
    private interface Use {
        StatementDef of(ClassDef.ClassDefBuilder definition, VariableDef.This self, TypeDef type, Values values, ExpressionDef value);
    }

    private static Map<String, Use> uses() {
        Map<String, Use> uses = new LinkedHashMap<>();
        uses.put("result", (definition, self, type, v, value) -> value.returning());
        uses.put("local", (definition, self, type, v, value) -> {
            VariableDef.Local local = new VariableDef.Local("local", type);
            return StatementDef.multi(local.defineAndAssign(value), local.returning());
        });
        uses.put("field", (definition, self, type, v, value) -> {
            definition.addField(FieldDef.builder("held", type.makeNullable()).addModifiers(Modifier.PUBLIC).build());
            VariableDef held = self.field("held", type.makeNullable());
            return StatementDef.multi(held.assign(value), held.returning());
        });
        uses.put("argument", (definition, self, type, v, value) -> {
            MethodDef take = MethodDef.builder("take").addModifiers(Modifier.PUBLIC).returns(type).addParameter("value", type)
                .build((other, parameters) -> parameters.get(0).returning());
            definition.addMethod(take);
            return self.invoke(take, value).returning();
        });
        uses.put("element", (definition, self, type, v, value) -> type.array().instantiate(value).arrayElement(0).returning());
        uses.put("conditional", (definition, self, type, v, value) ->
            new ExpressionDef.IfElse(v.flag().isTrue(), value, ((ClassTypeDef) type).getName().equals("java.lang.Cloneable") ? value : other(type), type).returning());
        uses.put("switch", (definition, self, type, v, value) -> v.switched(value, value, type).returning());
        uses.put("switch of a case that yields early", (definition, self, type, v, value) -> v.switched(
            new ExpressionDef.SwitchYieldCase(type, StatementDef.multi(v.flag().isTrue().doIf(value.returning()), value.returning())), value, type).returning());
        return uses;
    }

    private static ExpressionDef other(TypeDef type) {
        return type == COMPARABLE ? constant("other") : new ExpressionDef.Constant(LONG, 6L);
    }

    /** A class whose method returns the value that is written to the type, which another one gives as an Object. */
    private static void written(DiffModels m, String id, TypeDef type, Use use, Expression value) {
        String name = m.nextName();
        ClassDef.ClassDefBuilder definition = ClassDef.builder(name).addModifiers(Modifier.PUBLIC);
        MethodDef write = run("write", type).build((self, p) -> {
            Values values = new Values(p.get(0), p.get(1), p.get(2), p.get(3), p.get(1));
            return use.of(definition, self, type, values, value.apply(values));
        });
        definition.addMethod(write);
        definition.addMethod(run("run", TypeDef.OBJECT).build((self, p) -> self.invoke(write, p).returning()));
        m.addClass("comparable, " + id, definition, TYPES, INPUTS);
    }

    private static MethodDef.MethodDefBuilder run(String name, TypeDef returns) {
        return MethodDef.builder(name).addModifiers(Modifier.PUBLIC).returns(returns)
            .addParameter("flag", TypeDef.Primitive.BOOLEAN).addParameter("value", TypeDef.OBJECT)
            .addParameter("integer", TypeDef.of(Integer.class)).addParameter("aLong", LONG);
    }

    /** A method of a variable that is comparable to itself, called with texts and with boxes. */
    private static void bounded(DiffModels m) {
        TypeDef.TypeVariable variable = new TypeDef.TypeVariable("T", List.of(comparableOf(new TypeDef.TypeVariable("T"))));
        MethodDef least = MethodDef.builder("least").addModifiers(Modifier.PUBLIC).addTypeVariable(variable).returns(variable)
            .addParameter("first", variable).addParameter("second", variable)
            .build((self, p) -> new ExpressionDef.IfElse(p.get(0).invoke("compareTo", List.of(TypeDef.OBJECT), TypeDef.Primitive.INT, List.of(p.get(1)))
                .compare(OpType.LESS_THAN, constant(0)), p.get(0), p.get(1), variable).returning());
        Map<String, BiFunction<VariableDef.This, List<VariableDef.MethodParameter>, ExpressionDef>> calls = new LinkedHashMap<>();
        calls.put("texts", (self, p) -> self.invoke(least, p.get(1).cast(TypeDef.STRING), constant("b")));
        calls.put("constants", (self, p) -> self.invoke(least, constant("c"), constant("b")));
        calls.put("boxes", (self, p) -> self.invoke(least, p.get(3), new ExpressionDef.Constant(LONG, 9L)));
        calls.forEach((name, call) -> m.addClass("comparable, method of a bounded variable called with " + name,
            ClassDef.builder(m.nextName()).addModifiers(Modifier.PUBLIC).addMethod(least)
                .addMethod(run("run", TypeDef.OBJECT).build((self, p) -> call.apply(self, p).returning())), TYPES, INPUTS));
    }

    /** A class that is comparable to itself, compared by itself and by a compiled class. */
    private static void compared(DiffModels m) {
        Map<String, BiFunction<ExpressionDef, ExpressionDef, ExpressionDef>> comparisons = new LinkedHashMap<>();
        comparisons.put("itself", (first, second) -> first.invoke("compareTo", List.of(TypeDef.OBJECT), TypeDef.Primitive.INT, List.of(second)));
        comparisons.put("a compiled class", (first, second) -> ClassTypeDef.of(java.util.Objects.class).invokeStatic("compare",
            List.of(TypeDef.OBJECT, TypeDef.OBJECT, TypeDef.of(java.util.Comparator.class)), TypeDef.Primitive.INT, first, second,
            ClassTypeDef.of(java.util.Comparator.class).invokeStatic("naturalOrder", TypeDef.of(java.util.Comparator.class))));
        comparisons.forEach((name, comparison) -> {
            String typeName = m.nextName();
            ClassTypeDef type = ClassTypeDef.of(typeName);
            FieldDef text = FieldDef.builder("text", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.FINAL).build();
            MethodDef compareTo = MethodDef.builder("compareTo").addModifiers(Modifier.PUBLIC).overrides().returns(TypeDef.Primitive.INT).addParameter("other", type)
                .build((self, p) -> self.field(text).invoke("compareTo", List.of(TypeDef.STRING), TypeDef.Primitive.INT, List.of(p.get(0).field(text))).returning());
            m.addClass("comparable, class compared by " + name, ClassDef.builder(typeName).addModifiers(Modifier.PUBLIC).addSuperinterface(comparableOf(type))
                .addField(text)
                .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).build((self, p) -> self.field(text).assign(constant("b"))))
                .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("text", TypeDef.STRING).build((self, p) -> self.field(text).assign(p.get(0))))
                .addMethod(compareTo)
                .addMethod(run("run", TypeDef.OBJECT).build((self, p) -> type.instantiate(List.of(TypeDef.STRING), p.get(1).cast(TypeDef.STRING))
                    .newLocal("other", other -> comparison.apply(self, other).returning()))), TYPES, INPUTS);
        });
    }

    /** What can be null, compared by a text and by a box as the types they are comparable to, or by a type that says less of it. */
    private static void nullable(DiffModels m) {
        TypeDef text = TypeDef.STRING.makeNullable();
        TypeDef integer = TypeDef.of(Integer.class);
        Map<String, BiFunction<ExpressionDef, TypeDef, ExpressionDef>> arguments = new LinkedHashMap<>();
        arguments.put("a value", (value, type) -> value);
        arguments.put("a cast", (value, type) -> value.cast(TypeDef.OBJECT).cast(type));
        arguments.put("a null", (value, type) -> ExpressionDef.nullValue());
        arguments.put("a conditional that can be null", (value, type) -> new ExpressionDef.IfElse(value.isNull(), ExpressionDef.nullValue(), value, type));
        arguments.put("a conditional of a value it checks", (value, type) -> new ExpressionDef.IfElse(value.isNonNull(), value, ExpressionDef.nullValue(), type));
        for (TypeDef type : List.of(text, integer, integer.makeNullable())) {
            boolean isText = type == text;
            TypeDef comparedTo = isText ? TypeDef.STRING : integer;
            for (TypeDef receiver : List.of(comparableOf(comparedTo), comparableOf(TypeDef.wildcardSupertypeOf(comparedTo)))) {
                arguments.forEach((name, argument) -> m.addClass("comparable, " + receiver + " compared to " + name + " of " + type,
                    ClassDef.builder(m.nextName()).addModifiers(Modifier.PUBLIC).addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC)
                        .returns(TypeDef.Primitive.INT).addParameter("receiver", TypeDef.OBJECT).addParameter("value", type)
                        .build((self, p) -> p.get(0).cast(receiver).invoke("compareTo", List.of(TypeDef.OBJECT), TypeDef.Primitive.INT,
                            List.of(argument.apply(p.get(1), type))).returning())),
                    new Class<?>[]{Object.class, isText ? String.class : Integer.class},
                    List.of(isText ? new Object[]{"ab", "b"} : new Object[]{7, 9}, new Object[]{isText ? "ab" : 7, null})));
            }
        }
    }

    /** A class that is cloned by its own method, which the model says to override one or not. */
    private static void cloned(DiffModels m, Modifier visibility, boolean own, boolean overrides) {
        String name = m.nextName();
        ClassTypeDef type = ClassTypeDef.of(name);
        FieldDef held = FieldDef.builder("held", TypeDef.OBJECT.makeNullable()).addModifiers(Modifier.PUBLIC).build();
        MethodDef.MethodDefBuilder builder = MethodDef.builder("clone").addModifiers(visibility).returns(own ? type : TypeDef.OBJECT).addThrows(TypeDef.of(CloneNotSupportedException.class));
        if (overrides) {
            builder.overrides();
        }
        MethodDef clone = builder.build((self, p) -> self.superRef().invoke("clone", TypeDef.OBJECT).cast(own ? type : TypeDef.OBJECT).returning());
        m.addClass("comparable, " + visibility + " clone of " + (own ? "its type" : "an Object") + (overrides ? " that overrides" : ""),
            ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).addField(held).addMethod(clone)
                .addMethod(run("run", TypeDef.OBJECT).addThrows(TypeDef.of(CloneNotSupportedException.class)).build((self, p) -> StatementDef.multi(
                    self.field(held).assign(p.get(1)),
                    self.invoke(clone).cast(type).newLocal("copy", copy -> StatementDef.multi(
                        self.field(held).assign(constant("changed")), copy.field(held).returning()))))), TYPES, INPUTS);
    }

    /** A class whose constructor takes the value it holds, from another one that delegates to it. */
    private static void constructed(DiffModels m, TypeDef type) {
        String name = m.nextName();
        ClassTypeDef self = ClassTypeDef.of(name);
        FieldDef held = FieldDef.builder("held", type).addModifiers(Modifier.PUBLIC).build();
        m.addClass("comparable, constructor that takes a Comparable of some number", ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addField(held)
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).build((that, p) -> that.field(held).assign(constant(1))))
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("value", type).build((that, p) -> that.field(held).assign(p.get(0))))
            .addMethod(MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("value", type).addParameter("flag", TypeDef.Primitive.BOOLEAN)
                .build((that, p) -> StatementDef.multi(that.invokeConstructor(List.of(type), p.get(0)), p.get(1).isTrue().doIf(that.field(held).assign(constant(2))))))
            .addMethod(run("run", TypeDef.OBJECT).build((that, p) -> self.instantiate(List.of(type, TypeDef.Primitive.BOOLEAN), p.get(2), p.get(0)).newLocal("created", created ->
                created.field(held).returning()))), TYPES, INPUTS);
    }

    /** A class whose own clone gives null for a value that is no text. */
    private static void clonedToNull(DiffModels m, TypeDef returned) {
        FieldDef held = FieldDef.builder("held", TypeDef.OBJECT.makeNullable()).addModifiers(Modifier.PUBLIC).build();
        MethodDef clone = MethodDef.builder("clone").addModifiers(Modifier.PUBLIC).returns(returned).build((self, p) ->
            new ExpressionDef.IfElse(self.field(held).instanceOf(TypeDef.STRING), self.field(held).cast(TypeDef.STRING), ExpressionDef.nullValue(), returned).returning());
        m.addClass("comparable, clone that gives null as " + returned,
            ClassDef.builder(m.nextName()).addModifiers(Modifier.PUBLIC).addSuperinterface(CLONEABLE).addField(held).addMethod(clone)
                .addMethod(run("run", TypeDef.OBJECT.makeNullable()).build((self, p) -> StatementDef.multi(
                    self.field(held).assign(p.get(1)), self.invoke(clone).returning()))), TYPES, INPUTS);
    }
}
