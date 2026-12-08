package cn.edu.sit.agent.tool;

import cn.edu.sit.agent.runtime.CancellationContext;
import cn.edu.sit.agent.util.CodeFiles;

import java.io.IOException;
import java.time.Duration;
import java.util.regex.Pattern;

final class JavaCodeSearchEngine implements CodeSearchEngine
{
    private final long timeoutNanos;

    JavaCodeSearchEngine(Duration timeout)
    {
        timeoutNanos = timeout.toNanos();
    }

    @Override
    public Result search(Request request) throws IOException
    {
        Pattern pattern = Pattern.compile(request.regex() ? request.pattern() : Pattern.quote(request.pattern()),
                request.caseSensitive() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
        long deadline = System.nanoTime() + timeoutNanos;
        Page page = new Page(request);
        try
        {
            int unreadable = CodeFiles.walk(request.guard(), request.start(), (file, attributes) ->
            {
                checkDeadline(deadline);
                if (!request.includes(file, attributes.size())) return true;
                java.util.Optional<CodeFiles.Text> text;
                try
                {
                    text = CodeFiles.readText(request.guard(), file);
                } catch (IOException | cn.edu.sit.agent.policy.PolicyException unreadableFile)
                {
                    CancellationContext.throwIfCancelled();
                    page.partial("unreadable");
                    return true;
                }
                if (text.isEmpty()) return true;
                var lines = text.get().content().lines().toList();
                String path = CodeFiles.relative(request.guard(), file);
                int fileHits = 0;
                for (int index = 0; index < lines.size(); index++)
                {
                    checkDeadline(deadline);
                    if (pattern.matcher(new TimedLine(lines.get(index), deadline)).find())
                    {
                        if (!page.offer(path, lines, index + 1)) return false;
                        if (++fileHits > request.headLimit()) break;
                    }
                }
                return true;
            });
            if (unreadable > 0) page.partial("unreadable");
        } catch (SearchTimeout timeout)
        {
            CancellationContext.throwIfCancelled();
            page.partial("timeout");
        } catch (StackOverflowError excessiveRegexRecursion)
        {
            page.partial("regex_limit");
        }
        return page.result("java");
    }

    private static void checkDeadline(long deadline)
    {
        if (System.nanoTime() - deadline >= 0 || CancellationContext.isCancelled()) throw new SearchTimeout();
    }

    private static final class SearchTimeout extends RuntimeException
    {
    }

    private record TimedLine(String text, long deadline) implements CharSequence
    {
        @Override
        public int length()
        {
            return text.length();
        }

        @Override
        public char charAt(int index)
        {
            checkDeadline(deadline);
            return text.charAt(index);
        }

        @Override
        public CharSequence subSequence(int start, int end)
        {
            return new TimedLine(text.substring(start, end), deadline);
        }

        @Override
        public String toString()
        {
            return text;
        }
    }
}
