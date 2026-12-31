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
