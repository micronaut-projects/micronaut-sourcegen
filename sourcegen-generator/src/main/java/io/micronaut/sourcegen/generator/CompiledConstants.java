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
package io.micronaut.sourcegen.generator;

import io.micronaut.core.annotation.Internal;
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.lang.classfile.FieldModel;
import java.lang.reflect.AccessFlag;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The values of the constant variables (JLS 4.12.4) of classes that are not generated: a {@code static final} field of a
 * primitive type or {@code String} initialized with a constant expression.
 *
 * @since 2.3
 */
@Internal
public final class CompiledConstants {

    private static final Map<NamedField, Optional<Object>> COMPILED = new ConcurrentHashMap<>();

    private CompiledConstants() {
    }

    /**
     * The value of a constant as the compiler knows it, else as the class on the path of the generators has it: that may
     * be of another version than the one the written source is compiled with, and not every compiler tells the value.
     *
     * @param field The static field, of a class that is not generated
     * @param scope The scope of the file being written, whose context looks up the field
     * @return The value the field is a constant variable of, or {@code null} where it is none
     */
    @Nullable
    public static Object valueOf(VariableDef.StaticField field, GenerationScope scope) {
        ClassElement element = scope.typeLookup().classElement(field.ownerType().getName());
        if (element != null) {
            Optional<Object> value = element.getEnclosedElements(ElementQuery.ALL_FIELDS.named(field.name())).stream().findFirst()
                .filter(candidate -> candidate.isStatic() && candidate.isFinal())
                .map(FieldElement::getConstantValue);
            if (value.isPresent()) {
                return value.get();
            }
        }
        Class<?> owner = scope.typeLookup().loadClass(field.ownerType());
        return owner == null ? null : COMPILED.computeIfAbsent(new NamedField(owner, field.name()), CompiledConstants::compiledValue).orElse(null);
    }

    /**
     * The value a compiled field is a constant of, read from its {@code ConstantValue} attribute: reflection does not
     * tell a constant variable from a field its class initializes.
     */
    private static Optional<Object> compiledValue(NamedField field) {
        FieldModel model = fieldOf(field.owner(), field.name());
        if (model == null || !model.flags().has(AccessFlag.STATIC) || !model.flags().has(AccessFlag.FINAL)) {
            return Optional.empty();
        }
        return model.findAttribute(Attributes.constantValue())
            .map(attribute -> converted(attribute.constant().constantValue(), model.fieldType().stringValue()));
    }

    /**
     * The field a class declares or inherits (JVMS 5.4.3.2), whichever classes see it: a source that names one it does not
     * see does not compile. The class file tells it without the types of the other fields, which may be missing.
     */
    @Nullable
    private static FieldModel fieldOf(@Nullable Class<?> owner, String name) {
        if (owner == null) {
            return null;
        }
        for (FieldModel field : fieldsOf(owner)) {
            if (field.fieldName().equalsString(name)) {
                return field;
            }
        }
        for (Class<?> superinterface : owner.getInterfaces()) {
            FieldModel field = fieldOf(superinterface, name);
            if (field != null) {
                return field;
            }
        }
        return fieldOf(owner.getSuperclass(), name);
    }

    private static List<FieldModel> fieldsOf(Class<?> owner) {
        String binaryName = owner.getName();
        try (InputStream in = owner.getResourceAsStream(binaryName.substring(binaryName.lastIndexOf('.') + 1) + ".class")) {
            return in == null ? List.of() : ClassFile.of().parse(in.readAllBytes()).fields();
        } catch (IOException | IllegalArgumentException _) {
            return List.of();
        }
    }

    /**
     * A constant as the field types it: the class file holds a boolean, a char, a byte and a short as an int.
     */
    private static Object converted(Object value, String descriptor) {
        if (!(value instanceof Integer number)) {
            return value;
        }
        return switch (descriptor) {
            case "Z" -> number != 0;
            case "C" -> (char) number.intValue();
            case "B" -> number.byteValue();
            case "S" -> number.shortValue();
            default -> number;
        };
    }

    /**
     * @param owner The class a field is read on
     * @param name  The name of the field
     */
    private record NamedField(Class<?> owner, String name) {
    }
}
