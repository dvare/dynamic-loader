/*The MIT License (MIT)

2020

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


package org.dvare.dynamic.resources;

import javax.tools.FileObject;
import javax.tools.JavaFileManager;
import javax.tools.JavaFileObject;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

public class DynamicJavaFileManager extends MemoryFileManager {
    private final DynamicClassLoader classLoader;
    private final ClassLoader compilerView;
    private final Map<String, MemoryByteCode> outputs = new LinkedHashMap<>();

    public DynamicJavaFileManager(JavaFileManager fileManager, DynamicClassLoader classLoader) {
        super(fileManager, classLoader);
        this.classLoader = classLoader;
        // javac may close a URLClassLoader after annotation processing. Keep the runtime loader open.
        compilerView = new ClassLoader(classLoader) { };
    }

    /** Stage class files until javac completes the entire batch. */
    @Override
    public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                                               FileObject sibling) throws IOException {
        if (kind != JavaFileObject.Kind.CLASS) {
            return super.getJavaFileForOutput(location, className, kind, sibling);
        }
        return outputs.computeIfAbsent(className, MemoryByteCode::new);
    }

    /** Publish all outputs together after successful compilation. */
    public void commit() {
        classLoader.install(outputs);
    }

    @Override
    public ClassLoader getClassLoader(Location location) {
        return compilerView;
    }
}
