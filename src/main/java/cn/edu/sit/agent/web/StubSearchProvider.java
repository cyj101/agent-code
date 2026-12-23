package cn.edu.sit.agent.web;

import cn.edu.sit.agent.runtime.CancellationContext;

import java.io.IOException;
import java.util.List;

/**
 * Curated offline examples that the caller labels as simulated results.
 */
final class StubSearchProvider implements SearchProvider
{
    @Override
    public String name()
    {
        return "stub";
    }

    @Override
    public List<SearchResult> search(String query, int limit) throws IOException
    {
        CancellationContext.throwIfCancelled();
        if (!query.toLowerCase(java.util.Locale.ROOT).contains("java 17")) return List.of();
        return List.of(
                new SearchResult(1, "Java 17 长期支持版本示例", "https://example.com/java17/lts",
                        "Java 17 是长期支持版本（LTS）。", "离线示例"),
                new SearchResult(2, "JDK 支持周期示例", "https://example.com/java17/support",
                        "不同 JDK 发行商有各自的支持期限。", "离线示例"),
                new SearchResult(3, "确认支持政策示例", "https://example.com/java17/vendors",
                        "具体维护截止日需查阅所用发行版的官方路线图。", "离线示例")
        ).stream().limit(limit).toList();
    }
}
