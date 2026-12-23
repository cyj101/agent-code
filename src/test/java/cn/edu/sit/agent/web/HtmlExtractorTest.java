package cn.edu.sit.agent.web;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.nio.charset.Charset;

import static org.junit.jupiter.api.Assertions.*;

class HtmlExtractorTest {
    private final HtmlExtractor extractor = new HtmlExtractor();

    @Test void extractsSemanticContentAndDropsPageChrome() {
        var result = extractor.extract("""
                <html><head><title>JDK 发布说明</title><script>script junk</script></head>
                <body><nav>Navigation junk</nav><aside>Sidebar junk</aside><div class="sidebar-layout">
                  <main><header><h1>Java 17</h1></header><p>支持信息。</p>
                    <div class="ads-panel">Ad junk</div><p aria-hidden="true">Hidden junk</p>
                    <p id="downloads">发行版下载</p><iframe>Frame junk</iframe>
                  </main></div><footer>Footer junk</footer></body></html>
                """);
        assertEquals("JDK 发布说明", result.title());
        assertEquals("Java 17 支持信息。 发行版下载", result.text());
    }

    @Test void articleAndBodyFallbackStillExtractRealContent() {
        assertEquals("博客标题", extractor.extract("<h1>站点</h1><article><h1>博客标题</h1><p>正文</p></article>").title());
        assertEquals("简短正文", extractor.extract("<header>站点菜单</header><div>简短正文</div>").text());
        assertTrue(extractor.extract("<script>渲染页面</script><div id=app></div>").text().isBlank());
    }

    @Test void htmlMetaCharsetCanSupplyEncodingWhenHttpHasNone() throws Exception {
        byte[] html = "<meta charset=GB18030><title>文档</title><main>网页正文</main>".getBytes(Charset.forName("GB18030"));
        var result = extractor.extract(new ByteArrayInputStream(html), null);
        assertEquals("文档", result.title());
        assertEquals("网页正文", result.text());
    }
}
