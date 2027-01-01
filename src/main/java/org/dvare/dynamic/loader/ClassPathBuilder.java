package org.dvare.dynamic.loader;

import java.io.File;
import java.net.JarURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

public class ClassPathBuilder {
    public static final String pathSeparator = File.pathSeparator;

    public String getClassPath() {
        return System.getProperty("java.class.path", "");
    }

    /** Preserve parent-first lookup and decode file URLs without treating plus signs as spaces. */
    public String getClassPath(URLClassLoader loader) {
        Set<String> paths = new LinkedHashSet<>();
        collect(loader, paths);
        return String.join(pathSeparator, paths);
    }

    /** Add only local class directories and JARs that javac can read. */
    private void collect(ClassLoader loader, Set<String> paths) {
        if (loader == ClassLoader.getSystemClassLoader()) {
            paths.add(getClassPath());
        } else if (loader instanceof URLClassLoader urls) {
            collect(urls.getParent(), paths);
            for (URL entry : urls.getURLs()) {
                try {
                    URL file = "jar".equals(entry.getProtocol())
                            ? ((JarURLConnection) entry.openConnection()).getJarFileURL() : entry;
                    if ("file".equals(file.getProtocol())) {
                        paths.add(Path.of(file.toURI()).toString());
                    }
                } catch (java.io.IOException | java.net.URISyntaxException e) {
                    throw new IllegalArgumentException("Invalid classpath URL: " + entry, e);
                }
            }
        }
    }
}
