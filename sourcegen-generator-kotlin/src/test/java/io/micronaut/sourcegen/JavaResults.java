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

    /** The nullable type of a variable. */
    public static <T> @org.jspecify.annotations.Nullable T orNull(T value) {
        return value;
    }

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

    /** Gives a value, or none. */
    public interface Giver {
        Object give();
    }

    /** Gives a text, or null for all that its declaration says. */
    public interface TextGiver extends Marked.VariableGiver<String> {
    }

    /** Gives what its own variable says, or null for all that its declaration says. */
    public interface RenamedGiver<R> extends Marked.VariableGiver<R> {
    }

    /** Says something of a method that has nothing to do with null. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Label {
        Kind when();

        /** A test removes the constant where the annotation is read. */
        enum Kind {
            CURRENT
        }
    }

    /** Is named as an annotation that Kotlin knows, and is another one. */
    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface NotNull {
        Label.Kind when();
    }

    /** Gives no null, as an annotation says whose value is the default one. */
    public interface NonnullGiver {
        @javax.annotation.Nonnull
        Object give();
    }

    /** Gives an object or null, as the value of the annotation says. */
    public interface MaybeGiver {
        @javax.annotation.Nonnull(when = javax.annotation.meta.When.MAYBE)
        Object give();
    }

    /** Gives what its own variable says, which is not null. */
    public interface BoundedGiver<R extends @org.jspecify.annotations.NonNull Object> extends Marked.VariableGiver<R> {
    }

    /** Gives a text that is not null, as an annotation says that is not there at runtime. */
    public interface AnnotatedGiver extends Marked.VariableGiver<@org.eclipse.jdt.annotation.NonNull String> {
    }

    /** Gives a text that is not null, whatever it says of the variable of the one between. */
    public interface InheritedTextGiver extends Marked.NonNullGiver<@org.jspecify.annotations.Nullable String> {
    }

    /** Gives a text or null, as the one between says. */
    public interface InheritedNullableGiver extends Marked.OptionalGiver<String> {
    }

    /** Gives no null for a text, and has a method of the same name that can. */
    public interface OverloadedConverter extends Marked.Converter {
        @org.jspecify.annotations.Nullable
        default Object convert(Integer number) {
            return null;
        }
    }

    /** A method that takes any number of comparables of some number. */
    public interface NumberTaker {

        Object first(Comparable<? extends Number>... values);
    }

    /** Has a type that Kotlin maps to its own, which has no such argument. */
    public interface NumberChanger {
        Comparable<? extends Number> number(Comparable<? extends Number> value);
    }

    /** Has another field, of a type that a test hides. */
    public static class IncompleteHolder {
        public Comparable<? extends Number> number = 5;
        public Hidden hidden;
    }

    /** Has other methods, which name a type that a test hides. */
    public interface IncompleteChanger {
        Comparable<? extends Number> number(Comparable<? extends Number> value);

        default void all(java.util.List<Hidden> values) {
        }

        default void number(java.util.List<Hidden> values, int count) {
        }
    }

    /** Is not there where a test generates a class. */
    public interface Hidden {
    }

    /** Takes arrays with it. */
    public interface NumberChooser<T> {
        Comparable<? extends Number> choose(String[] names, int[][] numbers, T[] values, Comparable<? extends Number> value);
    }

    /** Takes values of types that Kotlin maps to its own. */
    public interface Selector {
        Comparable<String> select(Comparable<String> text, Comparable<? extends Number> number, Comparable<?> any, Cloneable array);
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

        /** Takes no null. */
        public static String take(Object value) {
            return "taken " + value.hashCode();
        }

        /** Gives no null. */
        public interface Giver {
            Object give();
        }

        /** Gives what its variable says. */
        public interface VariableGiver<T extends @org.jspecify.annotations.Nullable Object> {
            T give();
        }

        /** Gives what its own variable says. */
        public interface RenamedGiver<R extends @org.jspecify.annotations.Nullable Object> extends VariableGiver<R> {
        }

        /** Gives what its own variable says, which is not null. */
        public interface BoundedGiver<R> extends VariableGiver<R> {
        }

        /** Gives what a variable says that the one of another bounds. */
        public interface NestedGiver<R extends @org.jspecify.annotations.Nullable Object, Q extends R> extends VariableGiver<Q> {
        }

        /** Gives what a variable says that is not null, whatever the one that bounds it is. */
        public interface QualifiedGiver<R extends @org.jspecify.annotations.Nullable Object, Q extends @org.jspecify.annotations.NonNull R> extends VariableGiver<Q> {
        }

        /** Gives what a variable says that is not null, as one of its bounds is not. */
        public interface IntersectionGiver<R extends @org.jspecify.annotations.Nullable CharSequence & java.io.Serializable> extends VariableGiver<R> {
        }

        /** Gives what a variable says whose bounds are all nullable. */
        public interface NullableIntersectionGiver<R extends @org.jspecify.annotations.Nullable CharSequence & java.io.@org.jspecify.annotations.Nullable Serializable> extends VariableGiver<R> {
        }

        /** Gives an object or null, and has another annotation. */
        public interface LabelledGiver {
            @Label(when = Label.Kind.CURRENT)
            @NotNull(when = Label.Kind.CURRENT)
            @org.jspecify.annotations.Nullable
            Object give();
        }

        /** Gives a text, or null as the one between is not null-marked. */
        public interface PlatformGiver extends JavaResults.RenamedGiver<String> {
        }

        /** Gives what its own variable says, whatever the one between does. */
        public interface PassedGiver<Q extends @org.jspecify.annotations.Nullable Object> extends JavaResults.RenamedGiver<Q> {
        }

        /** Gives no null, whatever its variable says. */
        public interface NonNullGiver<T extends @org.jspecify.annotations.Nullable Object> extends VariableGiver<@org.jspecify.annotations.NonNull T> {
        }

        /** Gives null too, whatever its variable says. */
        public interface OptionalGiver<T extends @org.jspecify.annotations.Nullable Object> extends VariableGiver<@org.jspecify.annotations.Nullable T> {
        }

        /** Gives a text or null. */
        public interface NullableGiver extends VariableGiver<@org.jspecify.annotations.Nullable String> {
        }

        /** Gives an object or null. */
        public interface AnnotatedNullableGiver {
            @org.jspecify.annotations.Nullable
            Object give();
        }

        /** Gives a text that is not null. */
        public interface TextGiver extends VariableGiver<String> {
        }

        /** Takes what its variable says, and what is not null. */
        public static class Taking<T extends @org.jspecify.annotations.Nullable Object> {
            public boolean take(T value) {
                return value == null;
            }

            public boolean takeValue(@org.jspecify.annotations.NonNull T value) {
                return value == null;
            }
        }

        /** Gives no null, whatever its variable says. */
        public interface ObjectMapper<T extends @org.jspecify.annotations.Nullable Object> {
            Object map(T input);
        }

        /** Takes a text. */
        public interface TextMapper extends ObjectMapper<String> {
        }

        /** Gives a number that is not null. */
        public interface Numbers {
            Long give();
        }

        /** Gives no null for a text. */
        public interface Converter {
            Object convert(String text);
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
