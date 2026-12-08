package cn.edu.sit.agent.rag;

import com.huaban.analysis.jieba.JiebaSegmenter;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

final class RagQueryTokenizer
{
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_$][A-Za-z0-9_.$]*");
    private static final Pattern WORD_BREAK = Pattern.compile(
            "[_.$]+|(?<=[a-z0-9])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])");
    private static final Set<String> STOP = Set.of("的", "是", "啊", "呢", "吗", "请", "在", "在哪", "哪里",
            "怎么", "如何", "什么", "哪些", "一下", "的是", "一个", "可以", "这里", "那里", "告诉", "the", "is",
            "a", "an", "of", "how", "to", "where", "in", "what", "does");

    private RagQueryTokenizer()
    {
    }

    static List<String> tokenize(String query)
    {
        var words = new LinkedHashSet<String>();
        var ids = IDENTIFIER.matcher(query);
        while (ids.find())
        {
            add(words, ids.group());
            for (String part : WORD_BREAK.split(ids.group())) add(words, part);
        }
        if (query.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN))
        {
            List<String> segmented;
            synchronized (Chinese.SEGMENTER)
            {
                segmented = Chinese.SEGMENTER.sentenceProcess(query);
            }
            for (String word : segmented)
            {
                if (word.codePoints().anyMatch(cp -> Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN))
                {
                    add(words, word);
                }
            }
            if (query.contains("循环"))
            {
                add(words, "loop");
                add(words, "while");
            }
        }
        return words.stream().limit(32).toList();
    }

    private static void add(Set<String> words, String token)
    {
        String word = token.strip().toLowerCase(Locale.ROOT);
        if (word.codePoints().anyMatch(Character::isLetterOrDigit) && !STOP.contains(word)) words.add(word);
    }

    private static final class Chinese
    {
        private static final JiebaSegmenter SEGMENTER = new JiebaSegmenter();
    }
}
