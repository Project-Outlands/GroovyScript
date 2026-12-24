package net.prominic.groovyls.compiler;

import com.cleanroommc.groovyscript.sandbox.GroovyScriptSandbox;
import net.prominic.groovyls.classindex.ClassSource;
import net.prominic.groovyls.compiler.documentation.DocumentationFactory;
import net.prominic.groovyls.util.FileContentsTracker;

public interface ILanguageServerContext {

    GroovyScriptSandbox getSandbox();

    ClassSource getClassSource();

    FileContentsTracker getFileContentsTracker();

    DocumentationFactory getDocumentationFactory();
}
