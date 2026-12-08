package cn.edu.sit.agent.rag;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;

import java.util.Optional;

final class JavaSourceParser
{
    private static final ThreadLocal<JavaParser> PARSERS = ThreadLocal.withInitial(() -> new JavaParser(
            new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_17).setTabSize(1)));

    private JavaSourceParser()
    {
    }

    static Optional<CompilationUnit> parse(String source)
    {
        var result = PARSERS.get().parse(source);
        return result.isSuccessful() ? result.getResult() : Optional.empty();
    }
}
