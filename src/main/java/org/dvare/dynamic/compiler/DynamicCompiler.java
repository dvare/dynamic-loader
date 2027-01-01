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

import javax.lang.model.SourceVersion;
import javax.tools.*;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.stream.Stream;

/** A mutable compilation session. Use one per thread and close it after its instances finish. */
public class DynamicCompiler implements AutoCloseable {
    private List<CompilerDiagnostic> diagnostics = List.of();
    private boolean closed;

    private Integer release;
    private final JavaCompiler javaCompiler;
    private final StandardJavaFileManager standardFileManager;
    private final List<String> options = new ArrayList<>();
    private DynamicClassLoader classLoader;
    private final boolean writeClassFile;
    private final Set<DynamicClassLoader> retired = Collections.newSetFromMap(new WeakHashMap<>());
    private final List<JavaFileObject> sources = new ArrayList<>();
    private final Map<String, StringSource> replacements = new HashMap<>();
    private final CompilationCache cache = new CompilationCache();

    private final List<JavaFileObject> compilationUnits = new ArrayList<>();
    private final List<Diagnostic<? extends JavaFileObject>> errors = new ArrayList<>();
    private final List<Diagnostic<? extends JavaFileObject>> warnings = new ArrayList<>();
    private String classpath;

    public List<CompilerDiagnostic> getDiagnostics() {
        return diagnostics;
    }

    @Override
    public void close() throws IOException {
        if (!closed) {
            closed = true;
            cache.clear();
            sources.clear();
            replacements.clear();
            compilationUnits.clear();
            try (DynamicClassLoader loader = classLoader; StandardJavaFileManager files = standardFileManager) {
                closeRetiredLoaders();
            }
        }
    }

    /** Close still-reachable generations, collecting any failures. */
    private void closeRetiredLoaders() throws IOException {
        IOException failure = null;
        for (DynamicClassLoader old : List.copyOf(retired)) {
            try {
                old.close();
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
        }
        retired.clear();
        if (failure != null) {
            throw failure;
        }
    }

    /** Start with the Java platform only. Add dependencies explicitly with addClasspath. */
    public static DynamicCompiler isolated() throws IOException {
        DynamicCompiler compiler = new DynamicCompiler(ClassLoader.getPlatformClassLoader());
        compiler.classpath = "";
        compiler.standardFileManager.setLocation(StandardLocation.CLASS_PATH, List.of());
        return compiler;
    }

    /** Allow up to this many successful string builds to be reused. Zero disables caching. */
    public void setCacheCapacity(int capacity) {
        requireOpen();
        cache.configure(capacity);
    }

    /** Invalidate cached bytecode, for example after replacing a dependency on disk. */
    public void clearCache() {
        cache.clear();
    }

    /** Return the number of builds served from cached bytecode. */
    public long getCacheHits() {
        return cache.hits();
    }

    /** Queue a replacement for a named string source. The next build recompiles its dependents. */
    public void replaceSource(String name, String source) {
        requireOpen();
        boolean known = sources.stream().anyMatch(file ->
                file instanceof StringSource text && text.getClassName().equals(name));
        if (!known) {
            throw new IllegalArgumentException("Unknown string source: " + name);
        }
        replacements.put(name, new StringSource(name, Objects.requireNonNull(source)));
    }

    /** Recompile the complete source set in a new loader, retaining the last good generation on failure. */
    public Map<String, Class<?>> rebuild() throws DynamicCompilerException {
        return runBuild(true);
    }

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
        this.writeClassFile = writeClassFile;
        this.standardFileManager = javaCompiler.getStandardFileManager(null, null, null);
        this.classLoader = new DynamicClassLoader(new URL[0], classLoader, writeClassFile);

    }

    public void addSource(String className, String source) {
        addSource(new StringSource(className, source));
    }

    public void addSource(File sourceFile) {
        requireOpen();
        Iterable<? extends JavaFileObject> compilationUnitsIterable =
                standardFileManager.getJavaFileObjectsFromFiles(Collections.singletonList(sourceFile));
        for (JavaFileObject javaFileObject : compilationUnitsIterable) {
            addSource(javaFileObject);
        }
    }

    public void addSource(JavaFileObject javaFileObject) {
        requireOpen();
        compilationUnits.add(Objects.requireNonNull(javaFileObject));
    }

    /** Queue all Java sources under a directory in a stable order. */
    public void addSourceDirectory(Path directory) throws IOException {
        requireOpen();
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
        requireOpen();
        cache.clear();
        Path entry = path.toRealPath();
        classpath = classpath.isEmpty() ? entry.toString() : classpath + File.pathSeparator + entry;
        classLoader.addURL(entry.toUri().toURL());
    }

    /** Select the javac language, bytecode and platform API version for subsequent builds. */
    public void setRelease(int version) {
        if (version < 7 || version > Runtime.version().feature() ||
                !javaCompiler.getSourceVersions().contains(SourceVersion.valueOf("RELEASE_" + version))) {
            throw new IllegalArgumentException("Invalid Java release: " + version);
        }
        requireOpen();
        cache.clear();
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

    /** Add a javac option and invalidate previously compiled cache entries. */
    public void addCompilerOption(DynamicCompilerOption compilerOption, String compilerOptionValue) throws ArgumentNullException {
        if (compilerOption == null || compilerOptionValue == null) {
            throw new ArgumentNullException("Compiler option and value are required");
        }
        requireOpen();
        cache.clear();
        options.add(compilerOption.toString());
        options.add(compilerOptionValue);
    }

    /** JDK 17 is the minimum runtime. Kept for callers compiled against older releases. */
    @Deprecated
    public static boolean isJava9OrAbove() {
        return true;
    }

    /** Compile pending sources, reloading the whole generation when replacements are queued. */
    public Map<String, Class<?>> build() throws DynamicCompilerException {
        return runBuild(!replacements.isEmpty());
    }

    /** Prevent mutation or compilation once resources have been closed. */
    private void requireOpen() {
        if (closed) {
            throw new IllegalStateException("Compiler is closed");
        }
    }

    /** Clear pending changes even when javac rejects the batch. */
    private Map<String, Class<?>> runBuild(boolean reload) throws DynamicCompilerException {
        requireOpen();
        diagnostics = List.of();
        errors.clear();
        warnings.clear();
        try {
            if (reload) {
                return reloadSources();
            }
            Map<String, Class<?>> classes = compileInto(classLoader, compilationUnits, sources.isEmpty());
            sources.addAll(compilationUnits);
            return classes;
        } catch (LinkageError | ClassNotFoundException | IOException | IllegalArgumentException
                 | IllegalStateException | UncheckedIOException e) {
            throw new DynamicCompilerException(e);
        } finally {
            compilationUnits.clear();
            replacements.clear();
        }
    }

    /** Publish a candidate loader only after all its classes have loaded successfully. */
    private Map<String, Class<?>> reloadSources() throws IOException, DynamicCompilerException, ClassNotFoundException {
        List<JavaFileObject> next = new ArrayList<>();
        for (JavaFileObject source : sources) {
            if (source instanceof StringSource text) {
                source = replacements.getOrDefault(text.getClassName(), text);
            }
            next.add(source);
        }
        next.addAll(compilationUnits);
        DynamicClassLoader candidate = new DynamicClassLoader(classLoader.getURLs(), classLoader.getParent(), writeClassFile);
        try {
            Map<String, Class<?>> classes = compileInto(candidate, next, true);
            retired.add(classLoader);
            classLoader = candidate;
            sources.clear();
            sources.addAll(next);
            return classes;
        } finally {
            if (candidate != classLoader) {
                candidate.close();
            }
        }
    }

    /** Incremental batches depend on existing bytecode and always bypass the cache. */
    private Map<String, Class<?>> compileInto(DynamicClassLoader loader, List<JavaFileObject> batch,
                                              boolean complete) throws IOException, DynamicCompilerException, ClassNotFoundException {
        if (batch.isEmpty()) {
            return loader.getClasses();
        }
        Map<String, String> key = complete ? cache.key(batch) : Map.of();
        Map<String, byte[]> cached = cache.lookup(key);
        if (cached != null) {
            loader.restore(cached);
        } else {
            compileBatch(loader, batch);
        }
        Map<String, Class<?>> classes = loader.getClasses();
        if (cached == null && !key.isEmpty() && diagnostics.isEmpty()) {
            cache.store(key, loader.snapshot());
        }
        return classes;
    }

    /** Run javac once and discard outputs when any source fails. */
    private void compileBatch(DynamicClassLoader loader, List<JavaFileObject> batch) throws DynamicCompilerException {
        List<String> buildOptions = new ArrayList<>(options);
        if (release != null) {
            buildOptions.addAll(List.of("--release", release.toString()));
        }
        if (!classpath.isBlank()) {
            buildOptions.addAll(List.of("-classpath", classpath));
        }
        DynamicJavaFileManager files = new DynamicJavaFileManager(standardFileManager, loader);
        DiagnosticCollector<JavaFileObject> collector = new DiagnosticCollector<>();
        boolean success = javaCompiler.getTask(null, files, collector, buildOptions, null, batch).call();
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
        requireOpen();
        cache.clear();
        this.classpath = Objects.requireNonNull(classpath);
    }


}
