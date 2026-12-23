package cn.edu.sit.agent.web;

final class WebText
{
    private WebText()
    {
    }

    static String clean(String text)
    {
        var output = new StringBuilder(text.length());
        text.codePoints().filter(code -> code == '\n' || code == '\t' || code == '\r'
                        || !Character.isISOControl(code) && Character.getType(code) != Character.FORMAT)
                .forEach(output::appendCodePoint);
        return output.toString().strip();
    }

    static String limit(String text, int maxChars)
    {
        if (text.length() <= maxChars) return text;
        int end = Character.isHighSurrogate(text.charAt(maxChars - 1)) ? maxChars - 1 : maxChars;
        return text.substring(0, end);
    }
}
