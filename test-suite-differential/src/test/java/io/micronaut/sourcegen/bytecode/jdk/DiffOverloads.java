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

import org.jetbrains.annotations.NotNull;
import org.jspecify.annotations.NonNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.NullUnmarked;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The methods the models of {@link DiffArguments} and {@link DiffNulls} call: each says which overload it is, and what it was given.
 * They say nothing about nulls, as most of Java does not.
 */
@NullUnmarked
public final class DiffOverloads {

    private final String constructor;

    public DiffOverloads(Object value) {
        constructor = "Object " + classOf(value);
    }

    public DiffOverloads(Integer value) {
        constructor = "Integer";
    }

    public DiffOverloads(Long value) {
        constructor = "Long";
    }

    public String constructor() {
        return constructor;
    }

    public static String boxes(Object value) {
        return "Object " + classOf(value);
    }

    public static String boxes(Integer value) {
        return "Integer";
    }

    public static String boxes(Long value) {
        return "Long";
    }

    public static String boxes(String value) {
        return "String";
    }

    public static String primitives(Object value) {
        return "Object " + classOf(value);
    }

    public static String primitives(int value) {
        return "int";
    }

    public static String primitives(long value) {
        return "long";
    }

    public String second(int first, Object value) {
        return "Object " + classOf(value);
    }

    public String second(int first, Integer value) {
        return "Integer";
    }

    public String second(int first, long value) {
        return "long";
    }

    /** An annotation of a result says nothing of the parameters. */
    @NotNull
    public static String result(Object value) {
        return "Object " + classOf(value);
    }

    public static <T> String same(T first, T second) {
        return classOf(first) + " " + classOf(second);
    }

    public static <T> String variable(T value) {
        return classOf(value);
    }

    public static <T extends Number> String bounded(T value) {
        return classOf(value);
    }

    public static String number(Number value) {
        return classOf(value);
    }

    public static List<String> strings() {
        return new ArrayList<>();
    }

    public static String all(Object... values) {
        return "Object " + elements(Arrays.asList(values));
    }

    public static String all(String... values) {
        return "String";
    }

    public static String elements(List<?> values) {
        return values.stream().map(DiffOverloads::classOf).toList().toString();
    }

    private static String classOf(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    /** Overloads that take no null, as their class says. */
    @NullMarked
    public static final class Marked {

        private Marked() {
        }

        public static String notNull(Object value) {
            return "Object " + classOf(value);
        }

        public static String notNull(Integer value) {
            return "Integer";
        }

        public static String length(String value) {
            return "length " + value.length();
        }
    }

    /** Overloads that take no null, as their parameters say. */
    public static final class Annotated {

        private Annotated() {
        }

        public static String notNull(@NonNull Object value) {
            return "Object " + classOf(value);
        }

        public static String notNull(Integer value) {
            return "Integer";
        }
    }

    /** Overloads that take null, as an annotation of values that are not null always says of others. */
    public static final class Maybe {

        private Maybe() {
        }

        public static String nullable(@Nonnull(when = When.MAYBE) Object value) {
            return "Object " + classOf(value);
        }

        public static String nullable(Integer value) {
            return "Integer";
        }
    }

    /** Overloads that take null, which only what validates them refuses. */
    public static final class Validated {

        private Validated() {
        }

        public static String nullable(@Validation.NotNull Object value) {
            return "Object " + classOf(value);
        }

        public static String nullable(Integer value) {
            return "Integer";
        }
    }

    /** The annotations of a library that validates values. */
    private static final class Validation {

        @Retention(RetentionPolicy.RUNTIME)
        @interface Constraint {
        }

        @Constraint
        @Retention(RetentionPolicy.RUNTIME)
        @interface NotNull {
        }
    }

    /** When a value is not null, as in the annotations of JSR 305. */
    public enum When {
        ALWAYS, MAYBE
    }

    /** The annotation of JSR 305, of a package that keeps it to itself. */
    @Retention(RetentionPolicy.RUNTIME)
    @interface Nonnull {
        When when() default When.ALWAYS;
    }

    /** Overloads that take no null, as their parameters say to the compiler alone. */
    public static final class AnnotatedForCompiler {

        private AnnotatedForCompiler() {
        }

        public static String notNull(@NotNull Object value) {
            return "Object " + classOf(value);
        }

        public static String notNull(Integer value) {
            return "Integer";
        }
    }
}
