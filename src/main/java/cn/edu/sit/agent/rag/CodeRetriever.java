package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.runtime.CancellationContext;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.regex.Pattern;

public final class CodeRetriever {
    public static final int DEFAULT_TOP_K = 5;
    public static final int MAX_TOP_K = 30;
    public static final int MAX_QUERY_CHARS = 1000;
    private static final int GRAPH_LIMIT = 100;
    private static final double DUMMY_SEMANTIC_WEIGHT = 0.45;
    private static final Pattern NAME_BOUNDARY = Pattern.compile("[.$(),<>\\[\\]\\s]+");
    private static final Pattern WHILE_HEADER = Pattern.compile("\\bwhile\\s*\\(");
    private static final Comparator<Hit> BEST_FIRST = Comparator.comparingDouble(Hit::score).reversed()
            .thenComparing(hit -> hit.chunk().filePath()).thenComparingInt(hit -> hit.chunk().startLine())
            .thenComparing(hit -> hit.chunk().name());
    private final CodeIndex index;

    public CodeRetriever(CodeIndex index) {
        this.index = index;
    }

    public Path projectRoot() {
        return index.projectRoot();
    }

    public Outcome search(String query, int topK) throws IOException, SQLException {
        if (query.isBlank() || query.codePointCount(0, query.length()) > MAX_QUERY_CHARS || topK < 1 || topK > MAX_TOP_K) {
            throw new IllegalArgumentException("请输入 1–1000 个字符的查询，top_k 范围为 1–30");
        }
        try (VectorStore store = index.openExisting()) {
            if (store == null || store.stats().chunks() == 0) return new Outcome(false, false, List.of());
            float[] vector;
            try {
                vector = index.embedding().embed(query);
            } catch (IOException unavailable) {
                CancellationContext.throwIfCancelled();
                vector = new float[0];
            }
            if (vector.length != store.dimension()) vector = new float[0];
            var ranking = new Ranking(topK, vector, RagQueryTokenizer.tokenize(query),
                    index.embedding().provider().equals("dummy") ? DUMMY_SEMANTIC_WEIGHT : 1.0);
            store.forEachChunk(ranking::accept);
            ranking.flush();
            return new Outcome(true, vector.length == 0, ranking.best.stream().sorted(BEST_FIRST).toList());
        }
    }

    public Graph graph(String symbol) throws IOException, SQLException {
        if (symbol.isBlank() || symbol.length() > MAX_QUERY_CHARS) {
            throw new IllegalArgumentException("请输入要查询的类或方法名");
        }
        try (VectorStore store = index.openExisting()) {
            if (store == null) return new Graph(false, false, List.of());
            var relations = store.relations(symbol, GRAPH_LIMIT + 1).stream()
                    .filter(relation -> index.isCurrentSource(relation.fromFile())).toList();
            return new Graph(true, relations.size() > GRAPH_LIMIT, relations.stream().limit(GRAPH_LIMIT).toList());
        }
    }

    private static double lexical(CodeChunk chunk, List<String> words) {
        if (words.isEmpty()) return 0;
        String name = chunk.name().toLowerCase(Locale.ROOT);
        String path = chunk.filePath().toLowerCase(Locale.ROOT);
        String fileName = path.substring(path.lastIndexOf('/') + 1);
        String content = chunk.content().toLowerCase(Locale.ROOT);
        List<String> nameParts = List.of(NAME_BOUNDARY.split(name));
        double score = 0;
        for (String word : words) {
            // A full identifier contributes more than a substring inside an unrelated name.
            if (name.equals(word) || nameParts.contains(word)) score += 0.85;
            else if (name.contains(word)) score += 0.22;
            if (fileName.contains(word)) score += 0.15;
            else if (path.contains(word)) score += 0.03;
            if (word.equals("while") && WHILE_HEADER.matcher(content).find()) score += 0.70;
            else if (content.contains(word)) score += 0.25;
        }
        return score / Math.sqrt(words.size());
    }

    private static double cosine(float[] a, float[] b) {
        if (a.length != b.length || a.length == 0) return 0;
        double dot = 0;
        double aa = 0;
        double bb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += (double) a[i] * b[i];
            aa += (double) a[i] * a[i];
            bb += (double) b[i] * b[i];
        }
        return aa > 0 && bb > 0 ? dot / (Math.sqrt(aa) * Math.sqrt(bb)) : 0;
    }

    private final class Ranking {
        private final int topK;
        private final float[] queryVector;
        private final List<String> words;
        private final double semanticWeight;
        private final PriorityQueue<Hit> best = new PriorityQueue<>(BEST_FIRST.reversed());
        private final List<Hit> fileBest = new ArrayList<>(2);
        private String currentFile;
        private boolean currentSource;

        Ranking(int topK, float[] queryVector, List<String> words, double semanticWeight) {
            this.topK = topK;
            this.queryVector = queryVector;
            this.words = words;
            this.semanticWeight = semanticWeight;
        }

        void accept(CodeChunk chunk, float[] vector) {
            if (!chunk.filePath().equals(currentFile)) {
                flush();
                currentFile = chunk.filePath();
                currentSource = index.isCurrentSource(currentFile);
            }
            if (!currentSource) return;
            double semantic = Math.max(0, cosine(queryVector, vector));
            double keyword = lexical(chunk, words);
            if (semantic == 0 && keyword == 0) return;
            double typeBonus = switch (chunk.chunkType()) {
                case "method" -> 0.15;
                case "class" -> 0.10;
                default -> 0;
            };
            double dualBonus = semantic > 0 && keyword > 0 ? 0.10 : 0;
            fileBest.add(new Hit(chunk, semanticWeight * semantic + keyword + dualBonus + typeBonus));
            fileBest.sort(BEST_FIRST);
            if (fileBest.size() > 2) fileBest.remove(2);
        }

        void flush() {
            for (Hit hit : fileBest) {
                best.add(hit);
                if (best.size() > topK) best.remove();
            }
            fileBest.clear();
        }
    }

    public record Hit(CodeChunk chunk, double score) { }
    public record Outcome(boolean indexed, boolean keywordOnly, List<Hit> hits) { }
    public record Graph(boolean indexed, boolean partial, List<CodeRelation> relations) { }
}
