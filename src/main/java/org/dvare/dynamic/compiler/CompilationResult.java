package org.dvare.dynamic.compiler;

import org.dvare.dynamic.exceptions.DynamicCompilerException;

import javax.tools.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

/** An independent snapshot of a build, including all previously compiled classes on success. */
public final class CompilationResult {
    private final Map<String, Class<?>> classes;
    private final Map<String, byte[]> bytes;
    private final List<CompilerDiagnostic> diagnostics;
    private final DynamicCompilerException failure;
    private final Duration duration;

    /** Take ownership of a private bytecode snapshot. */
    CompilationResult(Map<String, Class<?>> classes, Map<String, byte[]> bytes, List<CompilerDiagnostic> diagnostics,
                      DynamicCompilerException failure, Duration duration) {
        this.classes = Map.copyOf(classes);
        this.bytes = new TreeMap<>(bytes);
        this.diagnostics = List.copyOf(diagnostics);
        this.failure = failure;
        this.duration = duration;
    }

    /** Whether the entire build succeeded. */
    public boolean isSuccessful() {
        return failure == null;
    }

    /** All generated classes indexed by binary name. */
    public Map<String, Class<?>> getClasses() {
        return classes;
    }

    /** All javac diagnostics in reporting order. */
    public List<CompilerDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    /** Compilation errors reported by javac. */
    public List<CompilerDiagnostic> getErrors() {
        return diagnostics.stream().filter(item -> item.kind() == Diagnostic.Kind.ERROR).toList();
    }

    /** Warnings including mandatory javac warnings. */
    public List<CompilerDiagnostic> getWarnings() {
        return diagnostics.stream().filter(item -> item.kind() == Diagnostic.Kind.WARNING
                || item.kind() == Diagnostic.Kind.MANDATORY_WARNING).toList();
    }

    /** The failure including its original cause, or null for successful builds. */
    public DynamicCompilerException getFailure() {
        return failure;
    }

    /** Time spent compiling and loading the batch. */
    public Duration getCompilationTime() {
        return duration;
    }

    /** Write the package tree into the specified directory. */
    public void writeToDirectory(Path root) throws IOException {
        requireSuccess();
        for (Map.Entry<String, byte[]> entry : bytes.entrySet()) {
            Path file = root.resolve(entry.getKey().replace('.', '/') + ".class");
            Files.createDirectories(file.getParent());
            Files.write(file, entry.getValue());
        }
    }

    /** Export the generated classes, including nested classes, in stable order. */
    public void writeToJar(Path file) throws IOException {
        requireSuccess();
        Files.createDirectories(file.toAbsolutePath().getParent());
        try (JarOutputStream jar = new JarOutputStream(Files.newOutputStream(file))) {
            for (Map.Entry<String, byte[]> entry : bytes.entrySet()) {
                JarEntry item = new JarEntry(entry.getKey().replace('.', '/') + ".class");
                item.setTime(0);
                jar.putNextEntry(item);
                jar.write(entry.getValue());
                jar.closeEntry();
            }
        }
    }

    /** Prevent failed builds from replacing an existing artifact. */
    private void requireSuccess() {
        if (!isSuccessful()) {
            throw new IllegalStateException("Cannot export a failed build", failure);
        }
    }
}
