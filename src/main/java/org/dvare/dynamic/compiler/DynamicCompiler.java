/*The MIT License (MIT)

Copyright (c) 2021 Muhammad Hammad

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in
all copies or substantial portions of the Sogiftware.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
THE SOFTWARE.*/


package org.dvare.dynamic.compiler;

import org.dvare.dynamic.exceptions.ArgumentNullException;
import org.dvare.dynamic.exceptions.DynamicCompilerException;
import org.dvare.dynamic.exceptions.JavaCompilerNotFoundException;
import org.dvare.dynamic.loader.ClassPathBuilder;
import org.dvare.dynamic.resources.DynamicClassLoader;
import org.dvare.dynamic.resources.DynamicJavaFileManager;
import org.dvare.dynamic.resources.StringSource;

import javax.tools.*;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.*;
import java.util.stream.Stream;

public class DynamicCompiler implements AutoCloseable {
    private List<CompilerDiagnostic> diagnostics = List.of();
    private boolean closed;

    public List<CompilerDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    @Override
    public void close() throws java.io.IOException {
        if (!closed) {
            closed = true;
            try (DynamicClassLoader loader = classLoader) {
                standardFileManager.close();
            }
        }
    }

    private Integer release;
    private final JavaCompiler javaCompiler;
    private final StandardJavaFileManager standardFileManager;
    private final List<String> options = new ArrayList<>();
    private final DynamicClassLoader classLoader;

    private final Collection<JavaFileObject> compilationUnits = new ArrayList<>();
    private final List<Diagnostic<? extends JavaFileObject>> errors = new ArrayList<>();
    private final List<Diagnostic<? extends JavaFileObject>> warnings = new ArrayList<>();
    private String classpath;

    public DynamicCompiler() {
        this(Thread.currentThread().getContextClassLoader());
    }

    public DynamicCompiler(ClassLoader classLoader) {
        this(classLoader, ToolProvider.getSystemJavaCompiler());
    }

    public DynamicCompiler(ClassLoader classLoader, JavaCompiler javaCompiler) {
        this(classLoader, javaCompiler, false);
    }

    public DynamicCompiler(ClassLoader classLoader, JavaCompiler javaCompiler, boolean writeClassFile) {

        if (javaCompiler == null) {
            throw new JavaCompilerNotFoundException("Java Compiler not found. JDK is required");
        }

        options.add("-Xlint:unchecked");
        ClassPathBuilder builder = new ClassPathBuilder();
        classpath = classLoader instanceof URLClassLoader parent
                ? builder.getClassPath(parent) : builder.getClassPath();
        this.javaCompiler = javaCompiler;
        this.standardFileManager = javaCompiler.getStandardFileManager(null, null, null);
        this.classLoader = new DynamicClassLoader(new URL[0], classLoader, writeClassFile);

    }

    public void addSource(String className, String source) {
        addSource(new StringSource(className, source));
    }

    public void addSource(File sourceFile) {
        Iterable<? extends JavaFileObject> compilationUnitsIterable =
                standardFileManager.getJavaFileObjectsFromFiles(Collections.singletonList(sourceFile));
        for (JavaFileObject javaFileObject : compilationUnitsIterable) {
            addSource(javaFileObject);

        }
    }

    public void addSource(JavaFileObject javaFileObject) {
        compilationUnits.add(javaFileObject);
    }

    /** Queue all Java sources under a directory in a stable order. */
    public void addSourceDirectory(Path directory) throws IOException {
        if (!Files.isDirectory(directory)) {
            throw new java.nio.file.NotDirectoryException(directory.toString());
        }
        try (Stream<Path> paths = Files.walk(directory)) {
            paths.filter(Files::isRegularFile).filter(path -> path.toString().endsWith(".java"))
                    .sorted().forEach(path -> addSource(path.toFile()));
        }
    }

    /** Add a local URL to both compilation and runtime lookup. */
    public void addClasspath(URL path) throws Exception {
        if (path == null) {
            throw new ArgumentNullException("path is empty");
        }
        addClasspath(Path.of(path.toURI()));
    }

    /** Resolve a JAR or class directory, including paths containing spaces. */
    public void addClasspath(Path path) throws IOException {
        Path entry = path.toRealPath();
        classpath = classpath.isEmpty() ? entry.toString() : classpath + File.pathSeparator + entry;
        classLoader.addURL(entry.toUri().toURL());
    }

    /** Select the javac language, bytecode and platform API version for subsequent builds. */
    public void setRelease(int version) {
        if (version < 7 || version > Runtime.version().feature() ||
                !javaCompiler.getSourceVersions().contains(javax.lang.model.SourceVersion.valueOf("RELEASE_" + version))) {
            throw new IllegalArgumentException("Invalid Java release: " + version);
        }
        release = version;
    }

    /** Compile one named source and return its primary class. */
    public static Class<?> compile(String name, String source) throws DynamicCompilerException, IOException {
        try (DynamicCompiler compiler = new DynamicCompiler()) {
            compiler.addSource(name, source);
            return compiler.requireClass(name);
        }
    }

    /** Build pending sources and instantiate a public no-argument constructor after checking the type. */
    public <T> T newInstance(String name, Class<T> type) throws DynamicCompilerException, ReflectiveOperationException {
        return requireClass(name).asSubclass(type).getConstructor().newInstance();
    }

    /** Resolve the requested class only from this compiler's generated output. */
    private Class<?> requireClass(String name) throws DynamicCompilerException {
        Class<?> result = build().get(name);
        if (result == null) {
            throw new DynamicCompilerException("Source did not produce " + name);
        }
        return result;
    }

    /** Return diagnostics on ordinary compilation failure without throwing. */
    public CompilationResult compile() {
        long start = System.nanoTime();
        try {
            Map<String, Class<?>> classes = build();
            return new CompilationResult(classes, classLoader.snapshot(), diagnostics, null,
                    Duration.ofNanos(System.nanoTime() - start));
        } catch (DynamicCompilerException failure) {
            return new CompilationResult(Map.of(), Map.of(), diagnostics, failure,
                    Duration.ofNanos(System.nanoTime() - start));
        }
    }

    /**
     * <p> possibility to add javac options
     *
     * @param compilerOption      javac option key
     * @param compilerOptionValue javac option value
     */
    public void addCompilerOption(DynamicCompilerOption compilerOption, String compilerOptionValue) throws ArgumentNullException {
        if (compilerOption == null) {
            throw new ArgumentNullException("Option key is empty");
        }
        options.add(compilerOption.toString());
        options.add(compilerOptionValue);
    }

    public static boolean isJava9OrAbove() {
        return Runtime.version().feature() >= 9;
    }

    public Map<String, Class<?>> build() throws DynamicCompilerException {

        if (closed) {
            throw new IllegalStateException("Compiler is closed");
        }
        diagnostics = List.of();
        errors.clear();
        warnings.clear();

        try {
            if (!compilationUnits.isEmpty()) {
                compileBatch();
            }
            return classLoader.getClasses();
        } catch (LinkageError | ClassNotFoundException | IllegalArgumentException | IllegalStateException | java.io.UncheckedIOException e) {
            throw new DynamicCompilerException(e);
        } finally {
            compilationUnits.clear();
        }
    }

    /** Run javac once and discard outputs when any source fails. */
    private void compileBatch() throws DynamicCompilerException {
        List<String> buildOptions = new ArrayList<>(options);
        if (release != null) {
            buildOptions.addAll(List.of("--release", release.toString()));
        }
        if (!classpath.isBlank()) {
            buildOptions.addAll(List.of("-classpath", classpath));
        }
        DynamicJavaFileManager files = new DynamicJavaFileManager(standardFileManager, classLoader);
        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
        boolean success = javaCompiler.getTask(null, files, collector, buildOptions, null, compilationUnits).call();
        diagnostics = collector.getDiagnostics().stream().map(CompilerDiagnostic::from).toList();
        for (Diagnostic<? extends JavaFileObject> diagnostic : collector.getDiagnostics()) {
            if (diagnostic.getKind() == Diagnostic.Kind.ERROR) {
                errors.add(diagnostic);
            } else {
                warnings.add(diagnostic);
            }
        }
        if (!success || !errors.isEmpty()) {
            throw new DynamicCompilerException("Compilation Error", errors);
        }
        files.commit();
    }

    private List<String> diagnosticToString(List<Diagnostic<? extends JavaFileObject>> diagnostics) {

        List<String> diagnosticMessages = new ArrayList<>();

        for (Diagnostic<? extends JavaFileObject> diagnostic : diagnostics) {
            diagnosticMessages.add("line: " + diagnostic.getLineNumber() + ", message: " + diagnostic.getMessage(Locale.US));
        }

        return diagnosticMessages;

    }

    public List<String> getErrors() {
        return diagnosticToString(errors);
    }

    public List<String> getWarnings() {
        return diagnosticToString(warnings);
    }

    public ClassLoader getClassLoader() {
        return classLoader;
    }

    public String getClasspath() {
        return classpath;
    }

    public void setClasspath(String classpath) {
        this.classpath = classpath;
    }


}