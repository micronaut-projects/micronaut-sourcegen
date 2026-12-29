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

import io.micronaut.sourcegen.generator.CompiledConstants;
import io.micronaut.sourcegen.generator.GenerationScope;
import io.micronaut.sourcegen.model.ClassTypeDef;
import io.micronaut.sourcegen.model.TypeDef;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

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

    private static Object valueOf(Class<?> owner, String name) {
        return CompiledConstants.valueOf(ClassTypeDef.of(owner).getStaticField(name, TypeDef.OBJECT), GenerationScope.of(null, null));
    }

    interface OfInterface {
        String OF_INTERFACE = "interface";
    }

    static class Constants {
        static final boolean BOOLEAN = true;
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

    static class Inheriting extends Constants implements OfInterface {
        static final int INT = Integer.parseInt("6");
    }
}
