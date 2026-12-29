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
package io.micronaut.sourcegen.bytecode.tck;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.sourcegen.model.AnnotationDef;
import io.micronaut.sourcegen.model.AnnotationObjectDef;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.EnumDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.FieldDef;
import io.micronaut.sourcegen.model.ObjectDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import javax.lang.model.element.Modifier;
import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.lang.annotation.Annotation;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The constant variables of a generated class (JLS 4.12.4): Java code compiled against the class file names them in an
 * annotation and in a {@code case} label, which it can only where the field has a {@code ConstantValue} attribute.
 *
 * <p>A backend runs these tests by extending this class and implementing
 * {@link #write(io.micronaut.sourcegen.model.ObjectDef)}.
 *
 * @since 2.3
 */
public abstract class ConstantFieldTck extends AbstractByteCodeWriterTck {

    private static final String CONSTANTS = "test.constants.Constants";
    private static final String CONSUMER = "test.constants.Consumer";

    @ParameterizedTest(name = "{0}")
    @MethodSource("constantFields")
    public void constantFieldIsAnAnnotationValue(ConstantField constant) throws Exception {
        // The variable is assigned the same value by the static initializer, so the constant has to equal it
        ClassDef definition = ClassDef.builder(CONSTANTS)
            .addModifiers(Modifier.PUBLIC)
            .addField(constantField("VALUE", constant.type(), constant.initializer()))
            .addField(FieldDef.builder("VARIABLE", constant.type())
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .initializer(constant.initializer())
                .build())
            .build();

        Class<?> consumer = compileConsumer("""
            package test.constants;

            import java.lang.annotation.Retention;
            import java.lang.annotation.RetentionPolicy;

            @Consumer.Value(Constants.VALUE)
            public class Consumer {
                @Retention(RetentionPolicy.RUNTIME)
                public @interface Value {
                    %s value();
                }
            }
            """.formatted(constant.javaType()), definition);

        assertEquals(constant.expected(), annotationValue(consumer));
        assertEquals(constant.expected(), staticValue(consumer, "VALUE"));
        assertEquals(constant.expected(), staticValue(consumer, "VARIABLE"));
        assertEquals(List.of("VARIABLE"), StaticFields.of(write(definition)).assigned());
    }

    @Test
    public void constantFieldsAreCaseLabels() throws Exception {
        ClassDef definition = ClassDef.builder(CONSTANTS)
            .addModifiers(Modifier.PUBLIC)
            .addField(constantField("TEXT", TypeDef.STRING, ExpressionDef.constant("first\nsecond")))
            .addField(constantField("NUMBER", TypeDef.Primitive.INT, ExpressionDef.constant(42)))
            .addField(constantField("LETTER", TypeDef.Primitive.CHAR, ExpressionDef.constant('x')))
            .addField(constantField("SMALL", TypeDef.Primitive.BYTE, TypeDef.Primitive.BYTE.constant((byte) -1)))
            .build();

        Class<?> consumer = compileConsumer("""
            package test.constants;

            public class Consumer {
                public static String text(String value) {
                    switch (value) {
                        case Constants.TEXT:
                            return "text";
                        default:
                            return "other";
                    }
                }

                public static String number(int value) {
                    switch (value) {
                        case Constants.NUMBER:
                            return "number";
                        case Constants.LETTER:
                            return "letter";
                        case Constants.SMALL:
                            return "small";
                        default:
                            return "other";
                    }
                }
            }
            """, definition);

        var text = consumer.getMethod("text", String.class);
        assertEquals("text", text.invoke(null, "first\nsecond"));
        assertEquals("other", text.invoke(null, "first"));
        var number = consumer.getMethod("number", int.class);
        assertEquals("number", number.invoke(null, 42));
        assertEquals("letter", number.invoke(null, (int) 'x'));
        assertEquals("small", number.invoke(null, -1));
        assertEquals("other", number.invoke(null, 0));
        // Nothing is left for a static initializer to assign
        assertEquals(List.of(), StaticFields.of(write(definition)).assigned());
    }

    @Test
    public void constantFieldsOfAnEnumAndAnAnnotationTypeAreAnnotationValues() throws Exception {
        FieldDef field = constantField("VALUE", TypeDef.STRING, ExpressionDef.constant("text"));
        for (ObjectDef definition : List.of(
            EnumDef.builder(CONSTANTS).addModifiers(Modifier.PUBLIC).addEnumConstant("FIRST").addField(field).build(),
            AnnotationObjectDef.builder(CONSTANTS).addModifiers(Modifier.PUBLIC).addField(field).build()
        )) {
            Class<?> consumer = compileConsumer("""
                package test.constants;

                import java.lang.annotation.Retention;
                import java.lang.annotation.RetentionPolicy;

                @Consumer.Value(Constants.VALUE)
                public class Consumer {
                    @Retention(RetentionPolicy.RUNTIME)
                    public @interface Value {
                        String value();
                    }
                }
                """, definition);

            assertEquals("text", annotationValue(consumer));
            assertEquals("text", staticValue(consumer, "VALUE"));
        }
    }

    @Test
    public void otherFieldsAreAssignedByTheirInitializers() throws Exception {
        ClassDef definition = ClassDef.builder(CONSTANTS)
            .addModifiers(Modifier.PUBLIC)
            .addField(FieldDef.builder("NOT_FINAL", TypeDef.STRING)
                .addModifiers(Modifier.PUBLIC, Modifier.STATIC)
                .initializer(ExpressionDef.constant("text"))
                .build())
            .addField(constantField("COMPUTED", TypeDef.STRING, ClassTypeDef.of(String.class)
                .invokeStatic("valueOf", TypeDef.STRING, ExpressionDef.constant(5))))
            .addField(constantField("CONCATENATED", TypeDef.STRING, ExpressionDef.constant("a").stringConcat(ExpressionDef.constant("b"))))
            .addField(constantField("WRAPPER", ClassTypeDef.of(Integer.class), ExpressionDef.constant(5)))
            .addField(constantField("OBJECT", TypeDef.OBJECT, ExpressionDef.constant("text")))
            .addField(constantField("NULL", TypeDef.STRING, ExpressionDef.nullValue()))
            .addField(FieldDef.builder("instance", TypeDef.Primitive.INT)
                .addModifiers(Modifier.PUBLIC, Modifier.FINAL)
                .initializer(ExpressionDef.constant(5))
                .build())
            .build();

        StaticFields fields = StaticFields.of(write(definition));
        assertEquals(Map.of(), fields.constants());
        assertEquals(List.of("NOT_FINAL", "COMPUTED", "CONCATENATED", "WRAPPER", "OBJECT", "NULL"), fields.assigned());

        Class<?> type = define(definition);
        assertEquals("text", type.getField("NOT_FINAL").get(null));
        assertEquals("5", type.getField("COMPUTED").get(null));
        assertEquals("ab", type.getField("CONCATENATED").get(null));
        assertEquals(5, type.getField("WRAPPER").get(null));
        assertEquals("text", type.getField("OBJECT").get(null));
        assertNull(type.getField("NULL").get(null));
        assertEquals(5, type.getField("instance").get(type.getConstructor().newInstance()));
    }

    /**
     * A field that the static initializer of the class assigns again has no constant: compiled code would inline the
     * first value, where the field holds the second.
     *
     * @param reassigning The definition
     * @throws Exception If the class cannot be written or loaded
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("reassigningDefinitions")
    public void fieldAssignedAgainByTheStaticInitializerIsNoConstant(ReassigningDefinition reassigning) throws Exception {
        ClassDef definition = reassigning.definition();

        StaticFields fields = StaticFields.of(write(definition));
        assertEquals(Map.of(), fields.constants());
        assertEquals(2, fields.assigned().stream().filter("VALUE"::equals).count());
        assertEquals(reassigning.expected(), define(definition).getField("VALUE").get(null));
    }

    /**
     * A subclass that does not declare the field inherits it, so an assignment that names the subclass is one of the
     * field (JVMS 5.4.3.2). A class that is only known by name may be such a subclass.
     *
     * @throws Exception If a class cannot be written or loaded
     */
    @Test
    public void fieldAssignedThroughASubclassIsNoConstant() throws Exception {
        ClassDef child = subclass("test.constants.Child", ClassTypeDef.of(CONSTANTS)).build();
        ClassDef grandchild = subclass("test.constants.Grandchild", child.asTypeDef()).build();
        // A field of another type is another field
        ClassDef other = subclass("test.constants.Other", ClassTypeDef.of(CONSTANTS))
            .addField(FieldDef.builder("VALUE", TypeDef.STRING).addModifiers(Modifier.PUBLIC, Modifier.STATIC).build())
            .build();
        for (ClassTypeDef owner : List.of(child.asTypeDef(), grandchild.asTypeDef(), other.asTypeDef(), ClassTypeDef.of("test.constants.Child"))) {
            ClassDef definition = assigningThrough(owner);

            assertEquals(new StaticFields(Map.of(), List.of("VALUE", "VALUE")), StaticFields.of(write(definition)), owner.getName());
            ClassLoader loader = load(definition, child, grandchild, other);
            assertEquals(2, loader.loadClass(CONSTANTS).getField("VALUE").get(null), owner.getName());
        }
    }

    /**
     * An assignment through a generated subclass may type the field as a variable of the subclass, which the JVM knows by
     * its bound.
     *
     * @throws Exception If a class cannot be written or loaded
     */
    @Test
    public void fieldAssignedAsAVariableOfASubclassIsNoConstant() throws Exception {
        ClassDef child = subclass("test.constants.Child", ClassTypeDef.of(CONSTANTS))
            .addTypeVariable(TypeDef.variable("T", TypeDef.STRING)).build();
        ClassDef definition = reassigning(constantField("VALUE", TypeDef.STRING, ExpressionDef.constant("first")),
            child.asTypeDef().getStaticField("VALUE", TypeDef.variable("T")).put(ExpressionDef.constant("second"))).build();

        assertEquals(new StaticFields(Map.of(), List.of("VALUE", "VALUE")), StaticFields.of(write(definition)));
        assertEquals("second", load(definition, child).loadClass(CONSTANTS).getField("VALUE").get(null));
    }

    /**
     * An assignment of the field another class declares by the same name leaves the constant.
     *
     * @param other The other class
     * @throws Exception If a class cannot be written, compiled or loaded
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("classesDeclaringTheirOwnField")
    public void fieldOfTheSameNameInAnotherClassLeavesTheConstant(ClassDef other) throws Exception {
        ClassDef definition = assigningThrough(other.asTypeDef());

        Class<?> consumer = compileConsumer("""
            package test.constants;

            public class Consumer {
                public static boolean matches(int value) {
                    switch (value) {
                        case Constants.VALUE:
                            return true;
                        default:
                            return false;
                    }
                }
            }
            """, definition);
        var matches = consumer.getMethod("matches", int.class);
        assertEquals(true, matches.invoke(null, 1));
        assertEquals(false, matches.invoke(null, 2));

        ClassLoader loader = load(definition, other);
        assertEquals(1, loader.loadClass(CONSTANTS).getField("VALUE").get(null));
        assertEquals(2, loader.loadClass(other.getName()).getField("VALUE").get(null));
    }

    @Test
    public void fieldOfTheSameNameInACompiledClassLeavesTheConstant() throws Exception {
        for (ClassTypeDef owner : List.of(ClassTypeDef.of(Declaring.class), ClassTypeDef.of(Declaring.class.getName()),
            ClassTypeDef.of(ClassElement.of(Declaring.class)), ClassTypeDef.of(Inheriting.class))) {
            Declaring.VALUE = 0;
            ClassDef definition = assigningThrough(owner);

            assertEquals(new StaticFields(Map.of("VALUE", 1), List.of("VALUE")), StaticFields.of(write(definition)), owner.toString());
            assertEquals(1, define(definition).getField("VALUE").get(null));
            assertEquals(2, Declaring.VALUE);
        }
    }

    @Test
    public void fieldOfTheSameNameAndAnotherTypeLeavesTheConstant() throws Exception {
        // The class is only known by its name, but no field of it is the constant
        ClassDef definition = reassigning(constantField("VALUE", TypeDef.Primitive.INT, ExpressionDef.constant(1)),
            ClassTypeDef.of("test.constants.Other").getStaticField("VALUE", TypeDef.STRING).put(ExpressionDef.constant("text"))).build();

        assertEquals(new StaticFields(Map.of("VALUE", 1), List.of("VALUE")), StaticFields.of(write(definition)));
    }

    /**
     * The classes that declare a static field by the name of the constant: an unrelated one, and a subclass, whose own
     * field hides the constant.
     *
     * @return The classes
     */
    static List<ClassDef> classesDeclaringTheirOwnField() {
        FieldDef field = FieldDef.builder("VALUE", TypeDef.Primitive.INT).addModifiers(Modifier.PUBLIC, Modifier.STATIC).build();
        return List.of(
            ClassDef.builder("test.constants.Other").addModifiers(Modifier.PUBLIC).addField(field).build(),
            subclass("test.constants.Child", ClassTypeDef.of(CONSTANTS)).addField(field).build()
        );
    }

    private static ClassDef.ClassDefBuilder subclass(String name, ClassTypeDef superclass) {
        return ClassDef.builder(name).addModifiers(Modifier.PUBLIC).superclass(superclass);
    }

    /** The constants, whose static initializer assigns 2 to the static {@code VALUE} it names through a type. */
    private static ClassDef assigningThrough(ClassTypeDef owner) {
        FieldDef value = constantField("VALUE", TypeDef.Primitive.INT, ExpressionDef.constant(1));
        return reassigning(value, owner.getStaticField(value).put(ExpressionDef.constant(2))).build();
    }

    /**
     * The definitions whose static initializer assigns the constant {@code VALUE} again: named through each of the ways
     * a model names the class, and in a block of an expression, wherever the static initializer evaluates that.
     *
     * @return The definitions
     */
    static List<ReassigningDefinition> reassigningDefinitions() {
        FieldDef value = constantField("VALUE", TypeDef.Primitive.INT, ExpressionDef.constant(1));
        ClassTypeDef constants = ClassTypeDef.of(CONSTANTS);
        StatementDef assignment = constants.getStaticField(value).put(ExpressionDef.constant(2));
        // switch (0) { default -> { VALUE = 2; yield 3; } }
        ExpressionDef block = new ExpressionDef.Switch(ExpressionDef.constant(0), TypeDef.Primitive.INT, Map.of(),
            new ExpressionDef.SwitchYieldCase(TypeDef.Primitive.INT,
                StatementDef.multi(assignment, ExpressionDef.constant(3).returning())));
        FieldDef holder = FieldDef.builder("held", TypeDef.Primitive.INT).addModifiers(Modifier.PUBLIC).build();
        // switch (0) { default -> { VALUE = 2; yield new Constants(); } }
        ExpressionDef instance = new ExpressionDef.Switch(ExpressionDef.constant(0), constants, Map.of(),
            new ExpressionDef.SwitchYieldCase(constants,
                StatementDef.multi(assignment, constants.instantiate().returning())));
        return List.of(
            new ReassigningDefinition("in a try", 2, reassigning(value, StatementDef.doTry(assignment)
                .doCatch(RuntimeException.class, exception -> exception.doThrow())).build()),
            new ReassigningDefinition("through the type of this", 2, reassigning(value,
                TypeDef.THIS.getStaticField(value).put(ExpressionDef.constant(2))).build()),
            new ReassigningDefinition("through the simple name", 2, reassigning(value,
                ClassTypeDef.of("Constants").getStaticField(value).put(ExpressionDef.constant(2))).build()),
            new ReassigningDefinition("in the block of a local variable", 2, reassigning(value,
                block.newLocal("local")).build()),
            new ReassigningDefinition("in the block of an operand", 2, reassigning(value,
                block.math(ExpressionDef.MathBinaryOperation.OpType.ADDITION, ExpressionDef.constant(1)).newLocal("local")).build()),
            new ReassigningDefinition("in the block of the instance of a field", 2, reassigning(value,
                instance.field(holder).newLocal("local")).addField(holder).build()),
            new ReassigningDefinition("in the block of a later field", 2, ClassDef.builder(CONSTANTS)
                .addModifiers(Modifier.PUBLIC)
                .addField(value)
                .addField(constantField("OTHER", TypeDef.Primitive.INT, block))
                .build()),
            // Its own initializer runs last, and assigns the first value again
            new ReassigningDefinition("in the block of an earlier field", 1, ClassDef.builder(CONSTANTS)
                .addModifiers(Modifier.PUBLIC)
                .addField(constantField("OTHER", TypeDef.Primitive.INT, block))
                .addField(value)
                .build())
        );
    }

    private static ClassDef.ClassDefBuilder reassigning(FieldDef value, StatementDef staticInitializer) {
        return ClassDef.builder(CONSTANTS).addModifiers(Modifier.PUBLIC).addField(value).addStaticInitializer(staticInitializer);
    }

    /**
     * The constants compiled code names: of every type a constant variable has, converted to the type of the field, in
     * the wrapper {@link ExpressionDef#constant(Object)} types a value as, and of an annotated type.
     *
     * @return The fields
     */
    static List<ConstantField> constantFields() {
        TypeDef.Primitive byteType = TypeDef.Primitive.BYTE;
        TypeDef.Primitive shortType = TypeDef.Primitive.SHORT;
        TypeDef.Primitive charType = TypeDef.Primitive.CHAR;
        TypeDef.Primitive intType = TypeDef.Primitive.INT;
        TypeDef.Primitive longType = TypeDef.Primitive.LONG;
        TypeDef.Primitive floatType = TypeDef.Primitive.FLOAT;
        TypeDef.Primitive doubleType = TypeDef.Primitive.DOUBLE;
        TypeDef.Primitive booleanType = TypeDef.Primitive.BOOLEAN;
        return List.of(
            new ConstantField("a String", TypeDef.STRING, ExpressionDef.constant("text"), "text"),
            new ConstantField("a String of several lines", TypeDef.STRING, ExpressionDef.constant("a\n\"b\"\r\n\\c\t\0"), "a\n\"b\"\r\n\\c\t\0"),
            new ConstantField("an empty String", TypeDef.STRING, ExpressionDef.constant(""), ""),
            new ConstantField("an annotated String", TypeDef.STRING.annotated(AnnotationDef.builder(ClassTypeDef.of(NonNull.class)).build()),
                ExpressionDef.constant("text"), "text"),
            new ConstantField("a nullable String", TypeDef.STRING.makeNullable(), ExpressionDef.constant("text"), "text"),
            new ConstantField("true", booleanType, ExpressionDef.trueValue(), true),
            new ConstantField("false", booleanType, ExpressionDef.falseValue(), false),
            new ConstantField("a byte", byteType, byteType.constant((byte) -5), (byte) -5),
            new ConstantField("a short", shortType, shortType.constant((short) -500), (short) -500),
            new ConstantField("a char", charType, ExpressionDef.constant('\uffff'), '\uffff'),
            new ConstantField("an int", intType, ExpressionDef.constant(Integer.MIN_VALUE), Integer.MIN_VALUE),
            new ConstantField("a zero", intType, ExpressionDef.constant(0), 0),
            new ConstantField("a long", longType, ExpressionDef.constant(Long.MIN_VALUE), Long.MIN_VALUE),
            new ConstantField("a float", floatType, ExpressionDef.constant(1.5f), 1.5f),
            new ConstantField("a float that is no number", floatType, ExpressionDef.constant(Float.NaN), Float.NaN),
            new ConstantField("a double", doubleType, ExpressionDef.constant(-0.0d), -0.0d),
            new ConstantField("an infinite double", doubleType, ExpressionDef.constant(Double.NEGATIVE_INFINITY), Double.NEGATIVE_INFINITY),
            new ConstantField("an int narrowed to a byte", byteType, ExpressionDef.constant(300), (byte) 300),
            new ConstantField("an int narrowed to a char", charType, ExpressionDef.constant(65), 'A'),
            new ConstantField("a byte of an int value", intType, byteType.constant(300), 44),
            new ConstantField("a char widened to an int", intType, ExpressionDef.constant('a'), 97),
            new ConstantField("an int widened to a long", longType, ExpressionDef.constant(-5), -5L),
            new ConstantField("an int widened to a float", floatType, ExpressionDef.constant(16), 16f),
            new ConstantField("a float widened to a double", doubleType, ExpressionDef.constant(0.1f), (double) 0.1f),
            new ConstantField("a double narrowed to a short", shortType, ExpressionDef.constant(1e10d), (short) (int) 1e10d),
            new ConstantField("an Integer", intType, ExpressionDef.constant((Object) 5), 5),
            new ConstantField("an Integer widened to a long", longType, ExpressionDef.constant((Object) 5), 5L),
            new ConstantField("a Character", charType, ExpressionDef.constant((Object) 'x'), 'x'),
            new ConstantField("a Boolean", booleanType, ExpressionDef.constant((Object) true), true)
        );
    }

    private static FieldDef constantField(String name, TypeDef type, ExpressionDef initializer) {
        return FieldDef.builder(name, type)
            .addModifiers(Modifier.PUBLIC, Modifier.STATIC, Modifier.FINAL)
            .initializer(initializer)
            .build();
    }

    private static Object annotationValue(Class<?> consumer) throws ReflectiveOperationException {
        Annotation annotation = consumer.getAnnotations()[0];
        return annotation.annotationType().getMethod("value").invoke(annotation);
    }

    /** The value a static field of the constants has at run time, which a consumer may have inlined. */
    private static @Nullable Object staticValue(Class<?> consumer, String name) throws ReflectiveOperationException {
        ClassLoader loader = consumer.getClassLoader();
        assertNotNull(loader);
        Field field = loader.loadClass(CONSTANTS).getField(name);
        return field.get(null);
    }

    /**
     * Compiles the source of a consumer against the class file of the definition, and loads both.
     */
    private Class<?> compileConsumer(String source, ObjectDef definition) throws IOException, ClassNotFoundException {
        byte[] constants = write(definition);
        Path directory = Files.createTempDirectory("constant-fields");
        try {
            Path constantsFile = classFile(directory, CONSTANTS);
            Files.createDirectories(constantsFile.getParent());
            Files.write(constantsFile, constants);
            Path sourceFile = Files.writeString(directory.resolve("Consumer.java"), source);
            JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
            assertNotNull(compiler, "No system Java compiler available");
            var messages = new ByteArrayOutputStream();
            int status = compiler.run(null, messages, messages, "-proc:none", "-encoding", "UTF-8",
                "-classpath", directory.toString(), "-d", directory.toString(), sourceFile.toString());
            assertEquals(0, status, () -> "The consumer does not compile:\n" + messages.toString(StandardCharsets.UTF_8));

            Map<String, byte[]> classes = new LinkedHashMap<>();
            classes.put(CONSTANTS, constants);
            try (Stream<Path> files = Files.list(constantsFile.getParent())) {
                for (Path file : files.filter(file -> !file.equals(constantsFile)).toList()) {
                    String fileName = file.getFileName().toString();
                    classes.put("test.constants." + fileName.substring(0, fileName.length() - ".class".length()), Files.readAllBytes(file));
                }
            }
            return new GeneratedClassLoader(classes).loadClass(CONSUMER);
        } finally {
            try (Stream<Path> files = Files.walk(directory)) {
                for (Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(file);
                }
            }
        }
    }

    private static Path classFile(Path directory, String name) {
        return directory.resolve(name.replace('.', '/') + ".class");
    }

    /**
     * A constant field.
     *
     * @param description What the field is
     * @param type        The type of the field
     * @param initializer The constant it is initialized with
     * @param expected    The value of the field
     */
    record ConstantField(String description, TypeDef type, ExpressionDef initializer, Object expected) {

        /** The type as a member of an annotation has it. */
        String javaType() {
            return type instanceof TypeDef.Primitive primitive ? primitive.name() : "String";
        }

        @Override
        public String toString() {
            return description;
        }
    }

    /**
     * A definition whose static initializer assigns the constant {@code VALUE} again.
     *
     * @param description How it assigns it
     * @param expected    The value the field has at run time
     * @param definition  The definition
     */
    record ReassigningDefinition(String description, int expected, ClassDef definition) {

        @Override
        public String toString() {
            return description;
        }
    }

    /** A compiled class that declares a static field by the name of the constant. */
    public static class Declaring {
        /** The field. */
        @SuppressWarnings({"checkstyle:VisibilityModifier", "checkstyle:StaticVariableName"})
        public static int VALUE;
    }

    /** A compiled class that inherits it. */
    public static class Inheriting extends Declaring {
    }

    /**
     * How a class file initializes its static fields.
     *
     * @param constants The values of the {@code ConstantValue} attributes, by field
     * @param assigned  The fields the static initializer assigns, in order
     */
    private record StaticFields(Map<String, Object> constants, List<String> assigned) {

        static StaticFields of(byte[] bytes) {
            var fields = new StaticFields(new LinkedHashMap<>(), new ArrayList<>());
            new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM9) {
                @Override
                public @Nullable FieldVisitor visitField(int access, String name, String descriptor,
                                                         @Nullable String signature, @Nullable Object value) {
                    if (value != null) {
                        fields.constants().put(name, value);
                    }
                    return null;
                }

                @Override
                public @Nullable MethodVisitor visitMethod(int access, String name, String descriptor,
                                                           @Nullable String signature, String @Nullable [] exceptions) {
                    if (!name.equals("<clinit>")) {
                        return null;
                    }
                    return new MethodVisitor(Opcodes.ASM9) {
                        @Override
                        public void visitFieldInsn(int opcode, String owner, String field, String fieldDescriptor) {
                            if (opcode == Opcodes.PUTSTATIC) {
                                fields.assigned().add(field);
                            }
                        }
                    };
                }
            }, 0);
            return fields;
        }
    }
}
