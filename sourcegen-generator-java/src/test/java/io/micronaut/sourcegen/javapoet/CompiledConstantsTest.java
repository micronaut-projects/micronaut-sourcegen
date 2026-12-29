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
package io.micronaut.sourcegen.javapoet;

import io.micronaut.inject.ast.ClassElement;
import io.micronaut.inject.ast.Element;
import io.micronaut.inject.ast.FieldElement;
import io.micronaut.inject.visitor.VisitorContext;
import io.micronaut.inject.visitor.VisitorContext.Language;
import io.micronaut.inject.writer.GeneratedFile;
import io.micronaut.sourcegen.JavaPoetSourceGenerator;
import io.micronaut.sourcegen.generator.CompiledConstants;
import io.micronaut.sourcegen.generator.GenerationScope;
import io.micronaut.sourcegen.model.ClassDef;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.ExpressionDef;
import io.micronaut.sourcegen.model.MethodDef;
import io.micronaut.sourcegen.model.StatementDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.lang.ref.WeakReference;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CompiledConstantsTest {

    @Test
    void readsTheConstantsOfACompiledClass() {
        Map.of(
            "BOOLEAN", true,
            "BYTE", (byte) -5,
            "SHORT", (short) -500,
            "CHAR", 'x',
            "INT", 5,
            "LONG", 5L,
            "FLOAT", 1.5f,
            "DOUBLE", 1.5,
            "STRING", "text"
        ).forEach((name, value) -> assertEquals(value, valueOf(Constants.class, name), name));
    }

    @Test
    void readsInheritedConstants() {
        assertEquals("text", valueOf(Inheriting.class, "STRING"));
        assertEquals("interface", valueOf(Inheriting.class, "OF_INTERFACE"));
        // Its own field hides the constant
        assertNull(valueOf(Inheriting.class, "INT"));
    }

    @Test
    void otherFieldsAreNoConstants() {
        for (String name : new String[] {"computed", "reassignable", "instance", "missing"}) {
            assertNull(valueOf(Constants.class, name), name);
        }
    }

    /** The type of another field may be of a library that is not on the path of the generators. */
    @Test
    void readsAConstantBesideAFieldOfAMissingType(@TempDir Path directory) throws Exception {
        Path missing = Files.writeString(directory.resolve("Missing.java"), "public class Missing { }");
        Path names = Files.writeString(directory.resolve("Names.java"), """
            public class Names {
                static final String NAME = "name";
                private Missing missing;
            }
            """);
        assertEquals(0, ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "-proc:none", "-d", directory.toString(), missing.toString(), names.toString()));
        Files.delete(directory.resolve("Missing.class"));

        try (URLClassLoader loader = new URLClassLoader(new URL[] {directory.toUri().toURL()})) {
            assertEquals("name", valueOf(loader.loadClass("Names"), "NAME"));
        }
    }

    /** A class whose bytes the loader does not hand out may declare the field, which then hides the inherited one. */
    @Test
    void constantOfAClassWithoutBytesIsUnknown() throws Exception {
        String child = Child.class.getName();
        ClassLoader loader = new ClassLoader(CompiledConstantsTest.class.getClassLoader()) {
            @Override
            protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
                if (!name.equals(child)) {
                    return super.loadClass(name, resolve);
                }
                Class<?> loaded = findLoadedClass(name);
                return loaded == null ? findClass(name) : loaded;
            }

            @Override
            protected Class<?> findClass(String name) throws ClassNotFoundException {
                try (InputStream in = CompiledConstantsTest.class.getClassLoader().getResourceAsStream(resourceOf(name))) {
                    byte[] bytes = in.readAllBytes();
                    return defineClass(name, bytes, 0, bytes.length);
                } catch (IOException e) {
                    throw new ClassNotFoundException(name, e);
                }
            }

            @Override
            public URL getResource(String name) {
                return name.equals(resourceOf(child)) ? null : super.getResource(name);
            }
        };

        assertEquals("child", valueOf(Child.class, "NAME"));
        assertNull(valueOf(loader.loadClass(child), "NAME"));
        assertEquals("parent", valueOf(loader.loadClass(Parent.class.getName()), "NAME"));
    }

    /**
     * The generators may run in a process that outlives the class loaders of the builds. A class that was not read tells
     * whether the JVM unloads any.
     */
    @Test
    void aClassThatWasReadCanBeUnloaded(@TempDir Path directory) throws Exception {
        Path names = Files.writeString(directory.resolve("Names.java"), "public class Names { static final String NAME = \"name\"; }");
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-proc:none", "-d", directory.toString(), names.toString()));

        WeakReference<Class<?>> read = classOfAnotherLoader(directory, true);
        WeakReference<Class<?>> notRead = classOfAnotherLoader(directory, false);
        for (int i = 0; i < 100 && (read.get() != null || notRead.get() != null); i++) {
            System.gc();
            Thread.sleep(20);
        }

        assumeTrue(notRead.get() == null, "The JVM unloads no class");
        assertNull(read.get());
    }

    private static WeakReference<Class<?>> classOfAnotherLoader(Path directory, boolean read) throws Exception {
        try (URLClassLoader loader = new URLClassLoader(new URL[] {directory.toUri().toURL()})) {
            Class<?> names = loader.loadClass("Names");
            if (read) {
                assertEquals("name", valueOf(names, "NAME"));
                assertNull(valueOf(names, "missing"));
            }
            return new WeakReference<>(names);
        }
    }

    private static String resourceOf(String name) {
        return name.replace('.', '/') + ".class";
    }

    /** The class on the path of the generators is of another version than the one the source is compiled with. */
    @Test
    void theCompilerTellsWhetherAFieldIsAConstant() {
        for (Language language : Language.values()) {
            assertEquals(6, valueOf(language, field(true, true, 6)), language.name());
            assertNull(valueOf(language, field(true, false, null)), language.name());
            // Groovy tells the initial value of a field that is not final
            assertNull(valueOf(language, field(true, false, 6)), language.name());
        }
        // Java tells the value of every constant
        assertNull(valueOf(Language.JAVA, field(true, true, null)));
        assertNull(valueOf(Language.JAVA, field(false, true, 6)));
        // Kotlin tells none, and has a constant of an object for a field that is not static
        assertEquals(5, valueOf(Language.KOTLIN, field(true, true, null)));
        assertEquals(5, valueOf(Language.KOTLIN, field(false, true, null)));
        // It does not tell every field either
        assertEquals(5, valueOf(Language.KOTLIN, null));
    }

    /** The body of a loop over a constant false is not written, but the compiler sees a field that is assigned later. */
    @Test
    void loopOverAFieldTheCompilerDoesNotTakeForAConstantIsWritten() throws Exception {
        ClassTypeDef flags = ClassTypeDef.of(Constants.class);
        ClassDef definition = ClassDef.builder("test.Loop").addMethod(MethodDef.builder("run").returns(TypeDef.Primitive.INT)
            .build((self, parameters) -> StatementDef.multi(
                flags.getStaticField("OFF", TypeDef.Primitive.BOOLEAN).isTrue().whileLoop(ExpressionDef.constant(1).returning()),
                ExpressionDef.constant(2).returning()))).build();

        for (Language language : List.of(Language.JAVA, Language.KOTLIN)) {
            assertTrue(write(definition, context(language, field(true, false, null))).contains("while ("), language.name());
            assertFalse(write(definition, context(language, field(true, true, false))).contains("while ("), language.name());
        }
    }

    private static String write(ClassDef definition, VisitorContext context) throws IOException {
        StringWriter source = new StringWriter();
        GeneratedFile file = mock(GeneratedFile.class);
        when(file.openWriter()).thenReturn(source);
        doCallRealMethod().when(file).write(any());
        when(context.visitGeneratedSourceFile(any(), any(), any(Element[].class))).thenReturn(Optional.of(file));
        new JavaPoetSourceGenerator().write(definition, context);
        return source.toString();
    }

    /** The value of the constant {@code INT}, 5 on the path of the generators, where a compiler has another field. */
    private static Object valueOf(Language language, FieldElement field) {
        return CompiledConstants.valueOf(ClassTypeDef.of(Constants.class).getStaticField("INT", TypeDef.Primitive.INT),
            GenerationScope.of(null, context(language, field)));
    }

    /** A compiler that has the field in {@link Constants}. */
    private static VisitorContext context(Language language, FieldElement field) {
        ClassElement element = mock(ClassElement.class);
        when(element.getEnclosedElements(any())).thenAnswer(invocation -> field == null ? List.of() : List.of(field));
        VisitorContext context = mock(VisitorContext.class);
        when(context.getLanguage()).thenReturn(language);
        when(context.getClassElement(Constants.class.getName())).thenReturn(Optional.of(element));
        return context;
    }

    private static FieldElement field(boolean isStatic, boolean isFinal, Object value) {
        FieldElement field = mock(FieldElement.class);
        when(field.isStatic()).thenReturn(isStatic);
        when(field.isFinal()).thenReturn(isFinal);
        when(field.getConstantValue()).thenReturn(value);
        return field;
    }

    private static Object valueOf(Class<?> owner, String name) {
        return CompiledConstants.valueOf(ClassTypeDef.of(owner).getStaticField(name, TypeDef.OBJECT), GenerationScope.of(null, null));
    }

    interface OfInterface {
        String OF_INTERFACE = "interface";
    }

    static class Constants {
        static final boolean BOOLEAN = true;
        static final boolean OFF = false;
        static final byte BYTE = -5;
        static final short SHORT = -500;
        static final char CHAR = 'x';
        static final int INT = 5;
        static final long LONG = 5;
        static final float FLOAT = 1.5f;
        static final double DOUBLE = 1.5;
        static final String STRING = "text";
        static final String computed = String.valueOf(5);
        static String reassignable = "text";
        final String instance = "text";
    }

    // Public, as a class of another loader extends it
    public static class Parent {
        static final String NAME = "parent";
    }

    static class Child extends Parent {
        static final String NAME = "child";
    }

    static class Inheriting extends Constants implements OfInterface {
        static final int INT = Integer.parseInt("6");
    }
}
