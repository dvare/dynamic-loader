package org.dvare.dynamic;

import org.dvare.dynamic.compiler.CompilationResult;
import org.dvare.dynamic.compiler.DynamicCompiler;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.function.IntSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class CompilationResultTest {
    @TempDir
    Path root;

    @Test
    void exportsJava17ClassesAndReusesJarWithUnicodeAndSpaces() throws Exception {
        Path source = Files.createDirectories(root.resolve("source tree/p"));
        Files.writeString(source.resolve("Price.java"), """
                package p;
                public record Price(int value) {
                    public enum Unit { EACH }
                }
                """);
        Files.writeString(source.resolve("ignored.txt"), "invalid");
        CompilationResult result;
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.setRelease(17);
            compiler.addSourceDirectory(root);
            result = compiler.compile();
        }
        assertThat(result.isSuccessful()).isTrue();
        assertThat(result.getClasses()).containsKeys("p.Price", "p.Price$Unit");
        assertThat(result.getCompilationTime()).isPositive();
        Path jar = root.resolve("café + tax/rules lib.jar");
        result.writeToJar(jar);
        result.writeToDirectory(root);
        byte[] bytes = Files.readAllBytes(root.resolve("p/Price.class"));
        assertThat(ByteBuffer.wrap(bytes).getShort(6)).isEqualTo((short) 61);
        try (DynamicCompiler consumer = new DynamicCompiler()) {
            consumer.addClasspath(jar.toUri().toURL());
            consumer.addSource("Total", """
                    public class Total implements java.util.function.IntSupplier {
                        public int getAsInt() { return new p.Price(42).value(); }
                    }
                    """);
            assertThat(consumer.newInstance("Total", IntSupplier.class).getAsInt()).isEqualTo(42);
            assertThrows(ClassCastException.class, () -> consumer.newInstance("Total", Runnable.class));
        }
    }

    @Test
    void failedResultRetainsDiagnosticsAndCannotOverwriteJar() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Broken", "public class Broken { int n = ; }");
            CompilationResult result = compiler.compile();
            assertThat(result.isSuccessful()).isFalse();
            assertThat(result.getErrors()).hasSize(1);
            assertThat(result.getFailure()).isInstanceOf(DynamicCompilerException.class);
            Path existing = Files.writeString(root.resolve("previous.jar"), "previous");
            assertThrows(IllegalStateException.class, () -> result.writeToJar(existing));
            assertThat(Files.readString(existing)).isEqualTo("previous");
            compiler.addSource("Broken", "public class Broken {}");
            assertThat(compiler.compile().isSuccessful()).isTrue();
            assertThat(result.getDiagnostics()).hasSize(1);
        }
    }

    @Test
    void compilesOneSourceWithNestedAndAnonymousClasses() throws Exception {
        Class<?> type = DynamicCompiler.compile("Factory", """
                public class Factory {
                    public static Runnable create() { return new Runnable() { public void run() {} }; }
                }
                """);
        assertThat(type.getMethod("create").invoke(null)).isInstanceOf(Runnable.class);
    }

    @Test
    void loadsCircularReferencesAndSealedTypes() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource("Shape", "public sealed interface Shape permits Circle { Circle next(); }");
            compiler.addSource("Circle", "public final class Circle implements Shape { public Circle next(){return this;} }");
            assertThat(compiler.build().get("Shape").getPermittedSubclasses()).containsExactly(compiler.build().get("Circle"));
        }
    }

    @Test
    void rejectsMissingPathsAndReportsDuplicateDefinitions() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            assertThrows(NoSuchFileException.class, () -> compiler.addClasspath(root.resolve("missing.jar")));
            compiler.addSource("A", "public class A {}");
            Class<?> first = compiler.build().get("A");
            compiler.addSource("A", "public class A {}");
            assertThrows(DynamicCompilerException.class, compiler::build);
            assertThat(compiler.build().get("A")).isSameAs(first);
        }
    }

    @Test
    void writesNewClassFilesWhenRequested() throws Exception {
        try (DynamicCompiler compiler = new DynamicCompiler(getClass().getClassLoader(),
                ToolProvider.getSystemJavaCompiler(), true)) {
            compiler.addSource("out.Generated", "package out; public class Generated {}");
            compiler.build();
            assertThat(Path.of("target/dynamic-classes/out/Generated.class")).isRegularFile();
        }
    }
}
