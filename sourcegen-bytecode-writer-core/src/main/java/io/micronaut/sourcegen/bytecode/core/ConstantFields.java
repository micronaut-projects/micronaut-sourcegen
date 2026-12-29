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
import io.micronaut.core.annotation.Internal;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.TypeHierarchy;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.constant.ConstantDesc;
import java.util.HashSet;
import java.util.Set;

/**
 * The fields of a definition both bytecode writers write with a {@code ConstantValue} attribute, as javac writes a
 * constant variable (JLS 4.12.4): the JVM assigns them, so the static initializer does not, and code compiled against
 * the class can name them in an annotation or a {@code case} label.
 *
 * @since 2.3
 */
@Internal
public final class ConstantFields {

    private final ObjectDef objectDef;
    private final String descriptor;
    /** The names of the static fields the static initializer assigns other than by their own initializers. */
    private final Set<String> assignedAgain = new HashSet<>();

    private ConstantFields(ObjectDef objectDef) {
        this.objectDef = objectDef;
        this.descriptor = TypeUtils.getDescriptor(objectDef.asTypeDef(), objectDef);
        if (objectDef instanceof ClassDef classDef) {
            classDef.getFields().stream()
                .filter(field -> field.getModifiers().contains(Modifier.STATIC))
                .forEach(field -> field.getInitializer().ifPresent(this::collectAssigned));
            if (classDef.getStaticInitializer() != null) {
                collectAssigned(classDef.getStaticInitializer());
            }
        } else if (objectDef instanceof AnnotationObjectDef annotationDef) {
            annotationDef.getFields().forEach(field -> field.getInitializer().ifPresent(this::collectAssigned));
        }
    }

    /**
     * The constant fields of a definition.
     *
     * @param objectDef The definition declaring the fields
     * @return The constant fields
     */
    public static ConstantFields of(ObjectDef objectDef) {
        return new ConstantFields(objectDef);
    }

    /**
     * The value of the {@code ConstantValue} attribute of a field: of one that is {@code static} and {@code final}, of a
     * primitive type or {@code String}, and initialized with a constant. It is the value the static initializer would
     * assign, converted to the type of the field, which the static initializer then must not assign. A field that the
     * static initializer assigns again, which the JVM accepts though Java does not, has none: code compiled against the
     * class would inline the first value.
     *
     * @param field The field
     * @return The value, an {@link Integer} for a {@code boolean}, {@code byte}, {@code short} and {@code char} as in
     * the class file, or {@code null} if the field has no such attribute
     */
    public @Nullable ConstantDesc valueOf(FieldDef field) {
        if (!field.getModifiers().contains(Modifier.STATIC) || !field.getModifiers().contains(Modifier.FINAL)
            || !(field.getInitializer().orElse(null) instanceof ExpressionDef.Constant constant)
            || assignedAgain.contains(field.getName())) {
            return null;
        }
        Object value = constant.value();
        TypeDef type = TypeHierarchy.unwrap(field.getType());
        if (type instanceof TypeDef.Primitive primitive) {
            if (value instanceof Boolean bool) {
                return primitive.equals(TypeDef.Primitive.BOOLEAN) ? Integer.valueOf(bool ? 1 : 0) : null;
            }
            // The type of the constant wins over the class of its value: a byte that holds 300 is 44
            return TypeHierarchy.unwrap(constant.type()) instanceof TypeDef.Primitive declared
                ? converted(converted(value, declared), primitive)
                : converted(value, primitive);
        }
        return value instanceof String string && type instanceof ClassTypeDef classType
            && classType.getName().equals(String.class.getName()) ? string : null;
    }

    /**
     * Collects the static fields of the definition a statement assigns, itself or in a statement or an expression nested
     * in it.
     */
    private void collectAssigned(StatementDef statement) {
        collectPuts(statement);
        // The expressions of a statement include those of the statements nested in it
        statement.nestedExpressionsStream().forEach(this::collectAssigned);
    }

    /**
     * Collects the static fields of the definition an expression assigns, in the block of a switch expression. The body
     * of a lambda is a method of its own, which cannot assign a final field.
     */
    private void collectAssigned(ExpressionDef expression) {
        if (expression instanceof ExpressionDef.SwitchYieldCase block) {
            collectAssigned(block.statement());
        } else if (expression instanceof VariableDef.Field instanceField) {
            collectAssigned(instanceField.instance());
        } else {
            expression.nestedExpressionsStream().forEach(this::collectAssigned);
        }
    }

    /**
     * Collects the static fields of the definition a statement, or one nested in it, assigns, not looking into
     * expressions.
     */
    private void collectPuts(@Nullable StatementDef statement) {
        switch (statement) {
            case StatementDef.PutStaticField put -> {
                if (TypeUtils.getDescriptor(put.field().ownerType(), objectDef).equals(descriptor)) {
                    assignedAgain.add(put.field().name());
                }
            }
            case StatementDef.Multi multi -> multi.statements().forEach(this::collectPuts);
            case StatementDef.If anIf -> collectPuts(anIf.statement());
            case StatementDef.IfElse ifElse -> {
                collectPuts(ifElse.statement());
                collectPuts(ifElse.elseStatement());
            }
            case StatementDef.While aWhile -> collectPuts(aWhile.statement());
            case StatementDef.Synchronized aSynchronized -> collectPuts(aSynchronized.statement());
            case StatementDef.Switch aSwitch -> {
                aSwitch.cases().values().forEach(this::collectPuts);
                collectPuts(aSwitch.defaultCase());
            }
            case StatementDef.Try aTry -> {
                collectPuts(aTry.statement());
                aTry.catches().forEach(aCatch -> collectPuts(aCatch.statement()));
                collectPuts(aTry.finallyStatement());
            }
            case null, default -> {
                // Assigns no static field, or does in an expression
            }
        }
    }

    /**
     * A number or a character converted to a primitive type as the JVM converts it.
     *
     * @return The converted value as the class file holds it, or {@code null} where the value or the type is not numeric
     */
    private static @Nullable ConstantDesc converted(@Nullable Object value, TypeDef.Primitive target) {
        Number number;
        if (value instanceof Character character) {
            number = (int) character;
        } else if (value instanceof Number aNumber) {
            number = aNumber;
        } else {
            return null;
        }
        return switch (target.name()) {
            case "byte" -> (int) number.byteValue();
            case "short" -> (int) number.shortValue();
            case "char" -> (int) (char) number.intValue();
            case "int" -> number.intValue();
            case "long" -> number.longValue();
            case "float" -> number.floatValue();
            case "double" -> number.doubleValue();
            default -> null;
        };
    }
}
