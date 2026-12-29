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
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import java.io.FileNotFoundException;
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

    /** The values of the fields that were read on a class, by name: kept with the class, which can still be unloaded. */
    private static final ClassValue<Map<String, Optional<Object>>> COMPILED = new ClassValue<>() {
        @Override
        protected Map<String, Optional<Object>> computeValue(Class<?> owner) {
            return new ConcurrentHashMap<>();
        }
    };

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
        FieldElement element = fieldElement(field, scope);
        if (element != null) {
            Object value = element.getConstantValue();
            if (!element.isFinal() || value != null && !element.isStatic()) {
                return null;
            }
            if (value != null || tellsEveryConstant(scope.visitorContext())) {
                return value;
            }
        }
        Class<?> owner = scope.typeLookup().loadClass(field.ownerType());
        return owner == null ? null
            : COMPILED.get(owner).computeIfAbsent(field.name(), name -> compiledValue(owner, name)).orElse(null);
    }

    /**
     * The field as the compiler sees it, or {@code null} where there is no compiler or it does not tell the field.
     */
    @Nullable
    private static FieldElement fieldElement(VariableDef.StaticField field, GenerationScope scope) {
        ClassElement owner = scope.typeLookup().classElement(field.ownerType().getName());
        return owner == null ? null
            : owner.getEnclosedElements(ElementQuery.ALL_FIELDS.named(field.name())).stream().findFirst().orElse(null);
    }

    /**
     * Whether a final field without a value is no constant: javac tells the value of every constant, while the elements
     * of other compilers may leave it out, as those of Kotlin do.
     */
    private static boolean tellsEveryConstant(@Nullable VisitorContext context) {
        return context != null && context.getLanguage() == VisitorContext.Language.JAVA;
    }

    /**
     * The value a compiled field is a constant of, read from its {@code ConstantValue} attribute: reflection does not
     * tell a constant variable from a field its class initializes.
     */
    private static Optional<Object> compiledValue(Class<?> owner, String name) {
        FieldModel model;
        try {
            model = fieldOf(owner, name);
        } catch (IOException | IllegalArgumentException _) {
            return Optional.empty();
        }
        if (model == null || !model.flags().has(AccessFlag.STATIC) || !model.flags().has(AccessFlag.FINAL)) {
            return Optional.empty();
        }
        return model.findAttribute(Attributes.constantValue())
            .map(attribute -> converted(attribute.constant().constantValue(), model.fieldType().stringValue()));
    }

    /**
     * The field a class declares or inherits (JVMS 5.4.3.2), whichever classes see it: a source that names one it does not
     * see does not compile. The class file tells it without the types of the other fields, which may be missing.
     *
     * @throws IOException If a class file on the way cannot be read: its class may declare the field, which then hides
     *                     the one that is inherited
     */
    @Nullable
    private static FieldModel fieldOf(@Nullable Class<?> owner, String name) throws IOException {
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

    private static List<FieldModel> fieldsOf(Class<?> owner) throws IOException {
        String binaryName = owner.getName();
        try (InputStream in = owner.getResourceAsStream(binaryName.substring(binaryName.lastIndexOf('.') + 1) + ".class")) {
            if (in == null) {
                throw new FileNotFoundException(binaryName);
            }
            return ClassFile.of().parse(in.readAllBytes()).fields();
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
}
