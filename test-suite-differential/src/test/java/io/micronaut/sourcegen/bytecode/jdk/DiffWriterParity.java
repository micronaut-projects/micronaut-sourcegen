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

import io.micronaut.sourcegen.bytecode.jdk.DiffModels.Ty;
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
import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static io.micronaut.sourcegen.bytecode.jdk.DiffModels.*;
import static io.micronaut.sourcegen.model.ExpressionDef.constant;

/**
 * The family of the shapes the bytecode writers disagreed on, with each other or with the sources: a constructor
 * delegating to {@code this(...)} in a class with an initialized field, a reference of variable arity bound to a field
 * that is assigned after the reference is created, and a value cast to a number where an {@code Object} is expected.
 */
final class DiffWriterParity {

    private DiffWriterParity() {
    }

    static void generate(DiffModels m) {
        constructorDelegation(m);
        varargsReferenceBoundToAField(m);
        numberCasts(m);
    }

    /**
     * {@code List items = new ArrayList(); M() { items.add("one"); } M(int n) { this(); } run() { return new
     * M(1).items.toString(); }}: the initializer runs once, in the constructor delegated to.
     */
    static void constructorDelegation(DiffModels m) {
        String name = m.nextName();
        ClassTypeDef self = ClassTypeDef.of(name);
        FieldDef items = FieldDef.builder("items", TypeDef.parameterized(ArrayList.class, String.class)).addModifiers(Modifier.PUBLIC)
            .initializer(ClassTypeDef.of(ArrayList.class).instantiate()).build();
        MethodDef plain = MethodDef.constructor().addModifiers(Modifier.PUBLIC)
            .build((aThis, p) -> aThis.field(items).invoke("add", TypeDef.Primitive.BOOLEAN, constant("one")));
        MethodDef delegating = MethodDef.constructor().addModifiers(Modifier.PUBLIC).addParameter("n", TypeDef.Primitive.INT)
            .build((aThis, p) -> aThis.invokeConstructor(plain));
        ClassDef.ClassDefBuilder b = ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addField(items)
            .addMethod(plain).addMethod(delegating)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).returns(TypeDef.STRING)
                .build((aThis, p) -> self.instantiate(List.of(TypeDef.Primitive.INT), constant(1)).field(items)
                    .invoke("toString", TypeDef.STRING).returning()));
        m.addClass("constructor delegating to this() runs the field initializers once", b, new Class<?>[0],
            List.<Object[]>of(new Object[0]));
    }

    /**
     * {@code Function<String, String> f = this.joiner::join; this.joiner = new Joiner("-second"); return f.apply(p0);}:
     * the reference reads the field where it is created.
     */
    static void varargsReferenceBoundToAField(DiffModels m) {
        String name = m.nextName();
        ClassTypeDef joinerType = ClassTypeDef.of(Joiner.class);
        FieldDef joiner = FieldDef.builder("joiner", joinerType).addModifiers(Modifier.PUBLIC)
            .initializer(joinerType.instantiate(constant("-first"))).build();
        ClassTypeDef function = TypeDef.parameterized(Function.class, String.class, String.class);
        MethodDef join;
        try {
            join = MethodDef.of(Joiner.class.getMethod("join", String[].class));
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(e);
        }
        ClassDef.ClassDefBuilder b = ClassDef.builder(name).addModifiers(Modifier.PUBLIC).addField(joiner)
            .addMethod(MethodDef.builder("run").addModifiers(Modifier.PUBLIC).addParameter("p0", TypeDef.STRING).returns(TypeDef.STRING)
                .build((aThis, p) -> function.methodReference(aThis.field(joiner), join).newLocal("f", f -> StatementDef.multi(
                    aThis.field(joiner).put(joinerType.instantiate(constant("-second"))),
                    f.invoke("apply", TypeDef.OBJECT, p.getFirst()).cast(TypeDef.STRING).returning()))));
        m.addClass("varargs reference bound to a field reads it where it is created", b, new Class<?>[] {String.class},
            STRING.samples().stream().map(sample -> new Object[] {sample}).toList());
    }

    /**
     * {@code Object run(Object p0) { return ((Number) p0).longValue(); }}: the {@code Long} of the cast, not the
     * number {@code p0} is.
     */
    static void numberCasts(DiffModels m) {
        for (Ty from : List.of(INT, NUMBER, OBJECT)) {
            for (Ty to : List.of(INT, LONG, DOUBLE)) {
                numberCast(m, from, from + " cast to " + to, value -> value.cast(to.def()));
            }
        }
        numberCast(m, INT, "int cast to Long", value -> value.cast(LONG_W.def()));
        numberCast(m, INT, "int cast to long and to Integer", value -> value.cast(LONG.def()).cast(INTEGER.def()));
    }

    private static void numberCast(DiffModels m, Ty from, String id, Function<ExpressionDef, ExpressionDef> cast) {
        m.add(id + " returned as Object", OBJECT, List.of(from), (self, p) -> cast.apply(p.getFirst()).returning());
        m.add(id + " in an Object local", OBJECT, List.of(from), (self, p) -> {
            var local = new VariableDef.Local("local", TypeDef.OBJECT);
            return StatementDef.multi(new StatementDef.DefineAndAssign(local, cast.apply(p.getFirst())), local.returning());
        });
        m.add(id + " passed as Object", STRING, List.of(from), (self, p) ->
            ClassTypeDef.of(String.class).invokeStatic("valueOf", List.of(TypeDef.OBJECT), TypeDef.STRING, cast.apply(p.getFirst())).returning());
        m.add(id + " as an Object result of a switch", OBJECT, List.of(from), (self, p) ->
            constant(1).asExpressionSwitch(TypeDef.OBJECT, Map.of(constant(1), cast.apply(p.getFirst())), constant("other")).returning());
    }

    /**
     * A receiver of a method of variable arity.
     */
    public static final class Joiner {
        private final String suffix;

        public Joiner(String suffix) {
            this.suffix = suffix;
        }

        public String join(String... parts) {
            return String.join("+", parts) + suffix;
        }
    }
}
