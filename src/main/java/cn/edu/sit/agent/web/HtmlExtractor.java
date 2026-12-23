package cn.edu.sit.agent.web;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Extracts text from already-downloaded HTML, without loading links or assets.
 */
public final class HtmlExtractor
{
    private static final Set<String> NOISE = Set.of("ad", "ads", "advert", "advertisement", "sidebar",
            "cookie", "promo", "newsletter", "breadcrumb", "navigation", "comments", "share");
    private static final String CONTENT = "article,main,[role=main]";

    public Extracted extract(String html)
    {
        return extract(Jsoup.parse(html));
    }

    Extracted extract(InputStream html, String charset) throws IOException
    {
        return extract(Jsoup.parse(html, charset, ""));
    }

    private Extracted extract(Document document)
    {
        document.select("script,style,noscript,iframe,object,embed,nav,aside,footer,form,template,svg,[hidden],[aria-hidden=true]").remove();
        var contentAncestors = new HashSet<Element>();
        for (Element content : document.select(CONTENT))
        {
            for (Element ancestor = content; ancestor != null && contentAncestors.add(ancestor); ancestor = ancestor.parent())
            {
            }
        }
        for (Element element : document.select("body [class],body [id]"))
        {
            if (contentAncestors.contains(element)) continue;
            if (isNoise(element.id()) || element.classNames().stream().anyMatch(HtmlExtractor::isNoise))
                element.remove();
        }
        Element main = firstWithText(document, List.of("main,[role=main]", "article"));
        if (main == null) main = document.body();
        if (main == document.body()) main.select("header").remove();
        String title = document.title();
        Element heading = main.selectFirst("h1");
        if (title.isBlank() && heading != null) title = heading.text();
        return new Extracted(WebText.clean(title), WebText.clean(main.text()));
    }

    private static Element firstWithText(Document document, List<String> selectors)
    {
        for (String selector : selectors)
        {
            for (Element element : document.select(selector)) if (element.hasText()) return element;
        }
        return null;
    }

    private static boolean isNoise(String marker)
    {
        String name = marker.toLowerCase(Locale.ROOT);
        return NOISE.stream().anyMatch(value -> name.equals(value) || name.startsWith(value + "-") || name.startsWith(value + "_"));
    }

    public record Extracted(String title, String text)
    {
    }
}
