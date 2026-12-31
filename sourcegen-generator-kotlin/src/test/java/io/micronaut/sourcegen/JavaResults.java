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
package io.micronaut.sourcegen;

/** Methods whose results can be null, which Kotlin knows of the ones with an annotation. */
public final class JavaResults {

    private JavaResults() {
    }

    @org.jspecify.annotations.Nullable
    public static String annotated(boolean flag) {
        return flag ? "text" : null;
    }

    /** The annotation is not there at runtime. */
    @org.jetbrains.annotations.Nullable
    public static String annotatedForCompiler(boolean flag) {
        return flag ? "text" : null;
    }

    public static String platform(boolean flag) {
        return flag ? "text" : null;
    }

    public static final Object NOTHING = null;

    @org.jspecify.annotations.Nullable
    public static StringBuilder missing;

    /** A class with a field. */
    public static class Held {
        public String text = "text";
        @org.jspecify.annotations.Nullable
        public StringBuilder annotated;
        /** The annotation is not there at runtime. */
        @org.jetbrains.annotations.Nullable
        public StringBuilder annotatedForCompiler;
    }

    /** A class that inherits the fields. */
    public static final class Holding extends Held {
    }

    /** A number that is no int. */
    public static final class NoNumber extends Number {
        @Override
        public int intValue() {
            throw new ArithmeticException();
        }

        @Override
        public long longValue() {
            return 1;
        }

        @Override
        public float floatValue() {
            return 1;
        }

        @Override
        public double doubleValue() {
            return 1;
        }
    }

    public static Integer box(boolean flag) {
        return flag ? 5 : null;
    }

    public static java.util.List<String> strings() {
        return new java.util.ArrayList<>();
    }

    public static java.util.function.Consumer<String> consumer() {
        return value -> { };
    }

    /** Takes an array. */
    public interface Taker {
        boolean take(String[] values);
    }

    /** A variable that takes no null, as its bound says. */
    public static <T extends @org.jspecify.annotations.NonNull Number> String bounded(T value) {
        return "Number";
    }

    public static String bounded(Integer value) {
        return "Integer";
    }

    /** Methods of a class whose results are not null where nothing says otherwise. */
    @org.jspecify.annotations.NullMarked
    public static final class Marked {

        private Marked() {
        }

        @org.jetbrains.annotations.Nullable
        public static String annotatedForCompiler(boolean flag) {
            return flag ? "text" : null;
        }

        /** A variable that takes null, as its bound says. */
        public static <T extends @org.jspecify.annotations.Nullable Number> String bounded(T value) {
            return value == null ? "null" : "Number";
        }

        public static String bounded(Integer value) {
            return "Integer";
        }
    }
}
