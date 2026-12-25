package org.dvare.dynamic.compiler;

import javax.tools.Diagnostic;
import javax.tools.JavaFileObject;
import java.util.Locale;

public record CompilerDiagnostic(Diagnostic.Kind kind, String source, long line, long column,
                                 String code, String message) {
    public static CompilerDiagnostic from(Diagnostic<? extends JavaFileObject> diagnostic) {
        JavaFileObject file = diagnostic.getSource();
        return new CompilerDiagnostic(diagnostic.getKind(), file == null ? null : file.getName(),
                diagnostic.getLineNumber(), diagnostic.getColumnNumber(),
                diagnostic.getCode(), diagnostic.getMessage(Locale.US));
    }
}
