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
package io.micronaut.sourcegen.bytecode.core;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.junit.jupiter.api.Test;

import javax.lang.model.element.Modifier;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class ConstantFieldsTest {

    private final AtomicInteger lookups = new AtomicInteger();

    @Test
    void writeThatMatchesNoConstantDoesNotLookUpItsOwner() {
        FieldDef limit = field("LIMIT", TypeDef.Primitive.INT, ExpressionDef.constant(5));
        ClassDef definition = definition(limit,
            write("OTHER", TypeDef.Primitive.INT, ExpressionDef.constant(6)),
            write("LIMIT", TypeDef.Primitive.LONG, ExpressionDef.constant(6L)));

        assertEquals(5, ConstantFields.of(definition, EnclosingScope.NONE).valueOf(limit));
        assertEquals(0, lookups.get());
    }

    @Test
    void writeOfAFieldThatIsNoConstantDoesNotLookUpItsOwner() {
        FieldDef computed = field("LIMIT", TypeDef.Primitive.INT,
            ClassTypeDef.of(Integer.class).invokeStatic("parseInt", TypeDef.Primitive.INT, ExpressionDef.constant("5")));
        ClassDef definition = definition(computed, write("LIMIT", TypeDef.Primitive.INT, ExpressionDef.constant(6)));

        assertNull(ConstantFields.of(definition, EnclosingScope.NONE).valueOf(computed));
        assertEquals(0, lookups.get());
    }

    @Test
    void writeThatMayBeOfAConstantLooksUpItsOwner() {
        FieldDef limit = field("LIMIT", TypeDef.Primitive.INT, ExpressionDef.constant(5));
        ClassDef definition = definition(limit, write("LIMIT", TypeDef.Primitive.INT, ExpressionDef.constant(6)));

        assertEquals(5, ConstantFields.of(definition, EnclosingScope.NONE).valueOf(limit));
        assertEquals(1, lookups.get());
    }

    /** The bound of a variable of the enclosing class is the type the JVM knows the assigned field by. */
    @Test
    void writeAsAVariableOfTheEnclosingClassIsOneOfTheConstant() {
        FieldDef name = field("NAME", TypeDef.STRING, ExpressionDef.constant("first"));
        ClassDef inner = ClassDef.builder("example.Outer$Inner")
            .addField(name)
            .addStaticInitializer(ClassTypeDef.of("example.Outer$Inner").getStaticField("NAME", TypeDef.variable("T"))
                .put(ExpressionDef.constant("second")))
            .build();
        ClassDef outer = ClassDef.builder("example.Outer")
            .addTypeVariable(TypeDef.variable("T", TypeDef.STRING))
            .addInnerType(inner)
            .build();

        assertNull(ConstantFields.of(inner, EnclosingScope.of(inner, outer.asTypeDef())).valueOf(name));
    }

    private static FieldDef field(String name, TypeDef type, ExpressionDef initializer) {
        return FieldDef.builder(name, type)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(initializer)
            .build();
    }

    private static ClassDef definition(FieldDef field, StatementDef... staticInitializer) {
        return ClassDef.builder("example.Definition")
            .addField(field)
            .addStaticInitializer(StatementDef.multi(List.of(staticInitializer)))
            .build();
    }

    private StatementDef write(String name, TypeDef type, ExpressionDef value) {
        return ClassTypeDef.of(unrelated()).getStaticField(name, type).put(value);
    }

    /** An element of a type that has nothing to do with the definition, which counts how often its fields are looked up. */
    private ClassElement unrelated() {
        InvocationHandler handler = (proxy, method, arguments) -> switch (method.getName()) {
            case "getName", "getCanonicalName", "toString" -> "example.Unrelated";
            case "getEnclosedElements" -> {
                lookups.incrementAndGet();
                yield List.of();
            }
            case "getSuperType" -> Optional.empty();
            case "getInterfaces" -> List.of();
            case "hashCode" -> System.identityHashCode(proxy);
            case "equals" -> proxy == arguments[0];
            default -> method.isDefault() ? InvocationHandler.invokeDefault(proxy, method, arguments) : defaultValue(method.getReturnType());
        };
        return (ClassElement) Proxy.newProxyInstance(ClassElement.class.getClassLoader(), new Class<?>[]{ClassElement.class}, handler);
    }

    private static Object defaultValue(Class<?> type) {
        return type == boolean.class ? false : type == int.class ? 0 : null;
    }
}
