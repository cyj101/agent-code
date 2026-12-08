package cn.edu.sit.agent.rag;

public record CodeChunk(String filePath, String chunkType, String name, int startLine, int endLine, String content)
{
    public String toEmbeddingText()
    {
        return "[" + chunkType + ":" + name + "]\n" + content;
    }
}
