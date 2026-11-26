package cn.edu.sit.agent.tool;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Pure text matching. Normalization locates spans; untouched source is never normalized. */
public final class TextEditMatcher {
    private static final Pattern NUMBER_PREFIX = Pattern.compile("^\\s*\\d+(?: \\| ?|→|\\t)(.*)$");
    private TextEditMatcher() { }

    public record Result(String content, int replacements, String mode, int firstLine) { }

    public static Result apply(String source, String oldText, String newText, boolean replaceAll) {
        if (oldText == null || oldText.isEmpty()) { throw new EditException("old_text 必须非空"); }
        String replacement = lineEndings(newText, source.contains("\r\n"));
        String needle = lineEndings(oldText, source.contains("\r\n"));
        List<Integer> exact = positions(source, needle);
        if (!exact.isEmpty()) { return exact(source, needle, replacement, replaceAll, "exact"); }
        if (!replaceAll) {
            Result normalized = normalized(source, oldText, replacement);
            if (normalized != null) { return normalized; }
        }
        String stripped = stripLineNumbers(oldText);
        if (stripped != null) {
            String strippedNew = stripLineNumbers(newText);
            Result result = apply(source, stripped, strippedNew == null ? newText : strippedNew, replaceAll);
            return new Result(result.content(), result.replacements(), "line-numbers/" + result.mode(), result.firstLine());
        }
        throw new EditException("old_text 在文件中不存在，请重新读取文件并提供准确上下文");
    }

    private static Result exact(String source, String needle, String replacement, boolean all, String mode) {
        List<Integer> matches = positions(source, needle);
        if (!all && matches.size() != 1) { throw duplicate(source, matches); }
        int first = matches.get(0);
        if (!all) {
            return new Result(source.substring(0, first) + replacement + source.substring(first + needle.length()),
                    1, mode, line(source, first));
        }
        StringBuilder out = new StringBuilder();
        int from = 0;
        int count = 0;
        int at;
        while ((at = source.indexOf(needle, from)) >= 0) {
            out.append(source, from, at).append(replacement);
            from = at + needle.length();
            count++;
        }
        return new Result(out.append(source.substring(from)).toString(), count, mode, line(source, first));
    }

    private static Result normalized(String source, String needle, String replacement) {
        MappedText haystack = normalize(source);
        String target = normalize(needle).text();
        if (target.isBlank()) { return null; }
        List<Integer> matches = positions(haystack.text(), target);
        if (matches.isEmpty()) { return null; }
        List<Integer> original = matches.stream().map(i -> haystack.starts().get(i)).toList();
        if (matches.size() != 1) { throw duplicate(source, original); }
        int at = matches.get(0);
        int end = at + target.length();
        // Do not replace half a character whose NFKC form expands (e.g. the fi ligature).
        if (at > 0 && haystack.starts().get(at).equals(haystack.starts().get(at - 1))
                || end < haystack.text().length() && haystack.ends().get(end - 1).equals(haystack.ends().get(end))) {
            throw new EditException("归一化匹配不能拆分原始字符，请提供更完整上下文");
        }
        int startOffset = haystack.starts().get(at);
        int endOffset = haystack.ends().get(end - 1);
        return new Result(source.substring(0, startOffset) + replacement + source.substring(endOffset),
                1, "normalized", line(source, startOffset));
    }

    private static MappedText normalize(String input) {
        StringBuilder text = new StringBuilder();
        List<Integer> starts = new ArrayList<>();
        List<Integer> ends = new ArrayList<>();
        int from = 0;
        while (from < input.length()) {
            int newline = input.indexOf('\n', from);
            int end = newline < 0 ? input.length() : newline;
            int trimmed = end;
            while (trimmed > from && Character.isWhitespace(input.charAt(trimmed - 1))) { trimmed--; }
            for (int i = from; i < trimmed; ) {
                int cp = input.codePointAt(i);
                int next = i + Character.charCount(cp);
                String piece = Normalizer.normalize(new String(Character.toChars(cp)), Normalizer.Form.NFKC)
                        .replace('“', '"').replace('”', '"').replace('‘', '\'').replace('’', '\'')
                        .replace('—', '-').replace('–', '-').replace('−', '-').replace('\u00a0', ' ');
                for (int j = 0; j < piece.length(); j++) {
                    text.append(piece.charAt(j)); starts.add(i); ends.add(next);
                }
                i = next;
            }
            if (newline < 0) { break; }
            text.append('\n'); starts.add(newline); ends.add(newline + 1);
            from = newline + 1;
        }
        return new MappedText(text.toString(), starts, ends);
    }

    public static String stripLineNumbers(String input) {
        if (input == null || input.isEmpty()) { return null; }
        String[] lines = input.replace("\r\n", "\n").split("\n", -1);
        StringBuilder result = new StringBuilder();
        boolean found = false;
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) { result.append('\n'); }
            if (lines[i].isEmpty()) { continue; }
            var matcher = NUMBER_PREFIX.matcher(lines[i]);
            if (!matcher.matches()) { return null; }
            found = true;
            result.append(matcher.group(1));
        }
        return found ? result.toString() : null;
    }

    private static List<Integer> positions(String source, String needle) {
        List<Integer> found = new ArrayList<>();
        for (int at = source.indexOf(needle); at >= 0; at = source.indexOf(needle, at + 1)) { found.add(at); }
        return found;
    }

    private static EditException duplicate(String source, List<Integer> starts) {
        return new EditException("old_text 出现多次（" + starts.size() + " 处，起始行 "
                + starts.stream().limit(3).map(i -> String.valueOf(line(source, i))).toList()
                + "），请增加上下文；需要全部精确替换时使用 replace_all=true");
    }

    private static int line(String source, int offset) {
        return 1 + (int) source.substring(0, offset).chars().filter(ch -> ch == '\n').count();
    }

    private static String lineEndings(String text, boolean crlf) {
        String lf = java.util.Objects.requireNonNull(text).replace("\r\n", "\n");
        return crlf ? lf.replace("\n", "\r\n") : lf;
    }

    private record MappedText(String text, List<Integer> starts, List<Integer> ends) { }

    public static final class EditException extends IllegalArgumentException {
        EditException(String message) { super(message); }
    }
}
