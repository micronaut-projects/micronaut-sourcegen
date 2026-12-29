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
import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.ElementQuery;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import io.micronaut.sourcegen.model.TypeHierarchy;
import io.micronaut.sourcegen.model.TypeLookup;
import io.micronaut.sourcegen.model.TypeOperations;
import io.micronaut.sourcegen.model.VariableDef;
import org.jspecify.annotations.Nullable;

import javax.lang.model.element.Modifier;
import java.lang.constant.ConstantDesc;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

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
    private final EnclosingScope enclosingScope;
    private final String descriptor;
    /**
     * The types the static initializer names in the assignments of a static field, other than by its own initializer.
     * Whether such a type has the field of the definition is only looked up for a field that is otherwise a constant, as
     * that may load classes.
     */
    private final Map<NamedField, List<TypeDef>> assignedOwners = new HashMap<>();

    private ConstantFields(ObjectDef objectDef, EnclosingScope enclosingScope) {
        this.objectDef = objectDef;
        this.enclosingScope = enclosingScope;
        this.descriptor = TypeUtils.getDescriptor(objectDef.asTypeDef(), objectDef);
        if (objectDef instanceof ClassDef classDef) {
            classDef.getFields().stream()
                .filter(field -> field.getModifiers().contains(Modifier.STATIC))
                .forEach(field -> field.getInitializer().ifPresent(this::collectAssigned));
            StatementDef staticInitializer = classDef.getStaticInitializer();
            if (staticInitializer != null) {
                collectAssigned(staticInitializer);
            }
        } else if (objectDef instanceof AnnotationObjectDef annotationDef) {
            annotationDef.getFields().forEach(field -> field.getInitializer().ifPresent(this::collectAssigned));
        }
    }

    /**
     * The constant fields of a definition.
     *
     * @param objectDef      The definition declaring the fields
     * @param enclosingScope The scope the definition is written in
     * @return The constant fields
     */
    public static ConstantFields of(ObjectDef objectDef, EnclosingScope enclosingScope) {
        return new ConstantFields(objectDef, enclosingScope);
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
            || !(field.getInitializer().orElse(null) instanceof ExpressionDef.Constant constant)) {
            return null;
        }
        ConstantDesc value = switch (TypeHierarchy.unwrap(field.getType())) {
            case TypeDef.Primitive primitive -> primitiveValueOf(constant, primitive);
            case ClassTypeDef type when type.getName().equals(String.class.getName())
                && constant.value() instanceof String string -> string;
            default -> null;
        };
        return value == null || isAssignedAgain(NamedField.of(field, objectDef, enclosingScope)) ? null : value;
    }

    private boolean isAssignedAgain(NamedField field) {
        return assignedOwners.getOrDefault(field, List.of()).stream().anyMatch(owner -> mayBeOfDefinition(owner, field));
    }

    private static @Nullable ConstantDesc primitiveValueOf(ExpressionDef.Constant constant, TypeDef.Primitive primitive) {
        Object value = constant.value();
        if (value instanceof Boolean) {
            if (!primitive.equals(TypeDef.Primitive.BOOLEAN)) {
                return null;
            }
            return Boolean.TRUE.equals(value) ? 1 : 0;
        }
        // The type of the constant wins over the class of its value: a byte that holds 300 is 44
        return TypeHierarchy.unwrap(constant.type()) instanceof TypeDef.Primitive declared
            ? converted(converted(value, declared), primitive)
            : converted(value, primitive);
    }

    /**
     * Collects the static fields a statement assigns, itself or in a statement or an expression nested in it.
     */
    private void collectAssigned(StatementDef statement) {
        collectPuts(statement);
        // The expressions of a statement include those of the statements nested in it
        statement.nestedExpressionsStream().forEach(this::collectAssigned);
    }

    /**
     * Collects the static fields an expression assigns, in the block of a switch expression. The body of a lambda is a
     * method of its own, which cannot assign a final field.
     */
    private void collectAssigned(ExpressionDef expression) {
        switch (expression) {
            case ExpressionDef.SwitchYieldCase block -> collectAssigned(block.statement());
            case VariableDef.Field instanceField -> collectAssigned(instanceField.instance());
            default -> expression.nestedExpressionsStream().forEach(this::collectAssigned);
        }
    }

    /**
     * Collects the static fields a statement, or one nested in it, assigns, not looking into expressions.
     */
    private void collectPuts(@Nullable StatementDef statement) {
        switch (statement) {
            case StatementDef.PutStaticField put -> {
                VariableDef.StaticField assigned = put.field();
                // The descriptor the writers give the instruction: a variable of a subclass is known by its bound
                ObjectDef scope = TypeUtils.fieldScope(assigned.ownerType(), objectDef, assigned.name());
                var field = new NamedField(assigned.name(), TypeUtils.getDescriptor(assigned.type(), scope, enclosingScope));
                assignedOwners.computeIfAbsent(field, name -> new ArrayList<>()).add(assigned.ownerType());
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
     * Whether the static field a type names is one of the definition: the type is the definition, or a subtype that
     * inherits the field, as neither it nor a type between them declares one of the name and the type (JVMS 5.4.3.2).
     * A type that is only known by its name may be such a subtype. It counts as one, since a field without its constant
     * still has the right value, where a constant the field does not keep is wrong in the code compiled against it.
     */
    private boolean mayBeOfDefinition(TypeDef owner, NamedField field) {
        TypeDef type = TypeHierarchy.unwrap(objectDef.getContextualType(owner));
        if (TypeUtils.getDescriptor(type, objectDef).equals(descriptor)) {
            return true;
        }
        if (!(type instanceof ClassTypeDef classType)) {
            return false;
        }
        ClassTypeDef declared = TypeOperations.declaredClass(classType);
        Stream<? extends TypeDef> supertypes;
        if (declared instanceof ClassTypeDef.ClassDefType generated) {
            ObjectDef generatedDef = generated.objectDef();
            if (fieldsOf(generatedDef).stream().anyMatch(declaredField -> NamedField.of(declaredField, generatedDef, enclosingScope).equals(field))) {
                return false;
            }
            supertypes = TypeHierarchy.superTypesOf(generatedDef).stream();
        } else if (declared instanceof ClassTypeDef.ClassElementType elementType) {
            ClassElement element = elementType.classElement();
            if (element.getEnclosedElements(ElementQuery.ALL_FIELDS.onlyDeclared().named(field.name())).stream()
                .anyMatch(declaredField -> TypeUtils.getDescriptor(TypeDef.of(declaredField.getType()), null).equals(field.descriptor()))) {
                return false;
            }
            supertypes = Stream.concat(element.getSuperType().stream(), element.getInterfaces().stream()).map(ClassTypeDef::of);
        } else {
            Class<?> loaded = TypeLookup.reflective().loadClass(declared);
            if (loaded == null) {
                return true;
            }
            if (declaresField(loaded, field)) {
                return false;
            }
            supertypes = Stream.concat(Stream.ofNullable(loaded.getSuperclass()), Arrays.stream(loaded.getInterfaces())).map(ClassTypeDef::of);
        }
        return supertypes.anyMatch(supertype -> mayBeOfDefinition(supertype, field));
    }

    private static List<FieldDef> fieldsOf(ObjectDef objectDef) {
        return switch (objectDef) {
            case ClassDef classDef -> classDef.getFields();
            case EnumDef enumDef -> enumDef.getFields();
            case AnnotationObjectDef annotationDef -> annotationDef.getFields();
            default -> List.of();
        };
    }

    private static boolean declaresField(Class<?> type, NamedField field) {
        try {
            return type.getDeclaredField(field.name()).getType().descriptorString().equals(field.descriptor());
        } catch (NoSuchFieldException | LinkageError e) {
            // It has no such field, or one of a class that is not on the path of the generators
            return false;
        }
    }

    /**
     * A number or a character converted to a primitive type as the JVM converts it.
     *
     * @return The converted value as the class file holds it, or {@code null} where the value or the type is not numeric
     */
    private static @Nullable ConstantDesc converted(@Nullable Object value, TypeDef.Primitive target) {
        Number number = switch (value) {
            case Character character -> (int) character;
            case Number aNumber -> aNumber;
            case null, default -> null;
        };
        if (number == null) {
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

    /**
     * A field as the JVM resolves it, by its name and its type.
     *
     * @param name       The name
     * @param descriptor The descriptor of its type
     */
    private record NamedField(String name, String descriptor) {

        static NamedField of(FieldDef field, ObjectDef declaring, EnclosingScope enclosingScope) {
            return new NamedField(field.getName(), TypeUtils.getDescriptor(field.getType(), declaring, enclosingScope));
        }
    }
}
