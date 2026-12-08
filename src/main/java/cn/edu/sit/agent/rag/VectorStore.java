package cn.edu.sit.agent.rag;

import cn.edu.sit.agent.runtime.CancellationContext;
import org.sqlite.SQLiteConfig;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.sql.*;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class VectorStore implements AutoCloseable
{
    private final Connection connection;

    VectorStore(Path database) throws SQLException
    {
        this(database, false);
    }

    VectorStore(Path database, boolean readOnly) throws SQLException
    {
        SQLiteConfig config = new SQLiteConfig();
        config.setReadOnly(readOnly);
        config.setBusyTimeout(5000);
        config.enforceForeignKeys(true);
        connection = config.createConnection("jdbc:sqlite:" + database);
        if (readOnly) return;
        try (var sql = connection.createStatement())
        {
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS indexed_files (
                        file_path TEXT PRIMARY KEY, sha256 TEXT NOT NULL
                    )
                    """);
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS code_chunks (
                        file_path TEXT NOT NULL REFERENCES indexed_files(file_path) ON DELETE CASCADE,
                        ordinal INTEGER NOT NULL, type TEXT NOT NULL, name TEXT NOT NULL,
                        start_line INTEGER NOT NULL, end_line INTEGER NOT NULL,
                        content TEXT NOT NULL, embedding BLOB NOT NULL,
                        PRIMARY KEY (file_path, ordinal)
                    )
                    """);
            sql.execute("""
                    CREATE TABLE IF NOT EXISTS code_relations (
                        from_file TEXT NOT NULL REFERENCES indexed_files(file_path) ON DELETE CASCADE,
                        from_name TEXT NOT NULL, to_file TEXT, to_name TEXT NOT NULL, type TEXT NOT NULL
                    )
                    """);
            sql.execute("CREATE INDEX IF NOT EXISTS relations_by_file ON code_relations(from_file)");
            sql.execute("CREATE INDEX IF NOT EXISTS relations_by_source ON code_relations(from_name)");
            sql.execute("CREATE INDEX IF NOT EXISTS relations_by_target ON code_relations(to_name)");
        } catch (SQLException failure)
        {
            try
            {
                connection.close();
            } catch (SQLException closeFailure)
            {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    Map<String, String> indexedFiles() throws SQLException
    {
        Map<String, String> files = new HashMap<>();
        try (var sql = connection.createStatement();
             var rows = sql.executeQuery("SELECT file_path, sha256 FROM indexed_files"))
        {
            while (rows.next()) files.put(rows.getString(1), rows.getString(2));
        }
        return files;
    }

    void replaceFiles(List<FileIndex> files, Collection<String> removed) throws SQLException, IOException
    {
        connection.setAutoCommit(false);
        try (var delete = connection.prepareStatement("DELETE FROM indexed_files WHERE file_path=?");
             var insertFile = connection.prepareStatement("INSERT INTO indexed_files(file_path, sha256) VALUES (?, ?)");
             var insertChunk = connection.prepareStatement("""
                     INSERT INTO code_chunks(file_path, ordinal, type, name, start_line, end_line, content, embedding)
                     VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                     """);
             var insertRelation = connection.prepareStatement("""
                     INSERT INTO code_relations(from_file, from_name, to_file, to_name, type) VALUES (?, ?, ?, ?, ?)
                     """))
        {
            int dimensions = dimension();
            for (String path : removed)
            {
                delete.setString(1, path);
                delete.addBatch();
            }
            for (FileIndex file : files)
            {
                delete.setString(1, file.path());
                delete.addBatch();
            }
            delete.executeBatch();
            for (FileIndex file : files)
            {
                CancellationContext.throwIfCancelled();
                insertFile.setString(1, file.path());
                insertFile.setString(2, file.sha256());
                insertFile.executeUpdate();
                int ordinal = 0;
                for (Entry entry : file.chunks())
                {
                    CodeChunk chunk = entry.chunk();
                    float[] vector = entry.vector();
                    if (dimensions == 0) dimensions = vector.length;
                    if (!file.path().equals(chunk.filePath()) || vector.length == 0 || vector.length != dimensions)
                    {
                        throw new SQLException("代码块路径或向量维度与索引不匹配");
                    }
                    insertChunk.setString(1, file.path());
                    insertChunk.setInt(2, ordinal++);
                    insertChunk.setString(3, chunk.chunkType());
                    insertChunk.setString(4, chunk.name());
                    insertChunk.setInt(5, chunk.startLine());
                    insertChunk.setInt(6, chunk.endLine());
                    insertChunk.setString(7, chunk.content());
                    insertChunk.setBytes(8, encode(vector));
                    insertChunk.addBatch();
                }
                for (CodeRelation relation : file.relations())
                {
                    if (!file.path().equals(relation.fromFile())) throw new SQLException("关系来源路径与索引不匹配");
                    insertRelation.setString(1, relation.fromFile());
                    insertRelation.setString(2, relation.fromName());
                    insertRelation.setString(3, relation.toFile());
                    insertRelation.setString(4, relation.toName());
                    insertRelation.setString(5, relation.relationType());
                    insertRelation.addBatch();
                }
                insertChunk.executeBatch();
                insertRelation.executeBatch();
            }
            CancellationContext.throwIfCancelled();
            connection.commit();
        } catch (SQLException | IOException | RuntimeException failure)
        {
            try
            {
                connection.rollback();
            } catch (SQLException rollbackFailure)
            {
                failure.addSuppressed(rollbackFailure);
                try
                {
                    connection.close();
                } catch (SQLException closeFailure)
                {
                    failure.addSuppressed(closeFailure);
                }
            }
            throw failure;
        } finally
        {
            if (!connection.isClosed()) connection.setAutoCommit(true);
        }
    }

    void forEachChunk(ChunkVisitor visitor) throws SQLException, IOException
    {
        try (var sql = connection.createStatement(); var rows = sql.executeQuery("""
                SELECT file_path, type, name, start_line, end_line, content, embedding
                FROM code_chunks ORDER BY file_path, ordinal
                """))
        {
            while (rows.next())
            {
                CancellationContext.throwIfCancelled();
                CodeChunk chunk = new CodeChunk(rows.getString(1), rows.getString(2), rows.getString(3),
                        rows.getInt(4), rows.getInt(5), rows.getString(6));
                visitor.accept(chunk, decode(rows.getBytes(7)));
            }
        }
    }

    List<CodeRelation> relations(String symbol, int limit) throws SQLException
    {
        String escaped = symbol.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        try (var sql = connection.prepareStatement("""
                SELECT from_file, from_name, to_file, to_name, type FROM code_relations
                WHERE from_name = ? OR from_name LIKE ? ESCAPE '\\'
                   OR from_name LIKE ? ESCAPE '\\' OR from_name LIKE ? ESCAPE '\\'
                   OR to_name = ? OR to_name LIKE ? ESCAPE '\\'
                   OR to_name LIKE ? ESCAPE '\\' OR to_name LIKE ? ESCAPE '\\'
                ORDER BY from_file, from_name, type, to_name LIMIT ?
                """))
        {
            for (int start : new int[]{1, 5})
            {
                sql.setString(start, symbol);
                sql.setString(start + 1, "%." + escaped);
                sql.setString(start + 2, escaped + "(%");
                sql.setString(start + 3, "%." + escaped + "(%");
            }
            sql.setInt(9, limit);
            var relations = new ArrayList<CodeRelation>();
            try (var rows = sql.executeQuery())
            {
                while (rows.next()) relations.add(new CodeRelation(rows.getString(1), rows.getString(2),
                        rows.getString(3), rows.getString(4), rows.getString(5)));
            }
            return relations;
        }
    }

    Stats stats() throws SQLException
    {
        try (var sql = connection.createStatement(); var counts = sql.executeQuery("""
                SELECT (SELECT COUNT(*) FROM indexed_files), (SELECT COUNT(*) FROM code_chunks),
                       (SELECT COUNT(*) FROM code_relations)
                """))
        {
            return new Stats(counts.getInt(1), counts.getInt(2), counts.getInt(3));
        }
    }

    int dimension() throws SQLException
    {
        try (var sql = connection.createStatement();
             var rows = sql.executeQuery("SELECT length(embedding) FROM code_chunks LIMIT 1"))
        {
            return rows.next() ? rows.getInt(1) / Float.BYTES : 0;
        }
    }

    private static byte[] encode(float[] vector)
    {
        ByteBuffer bytes = ByteBuffer.allocate(vector.length * Float.BYTES).order(ByteOrder.LITTLE_ENDIAN);
        bytes.asFloatBuffer().put(vector);
        return bytes.array();
    }

    private static float[] decode(byte[] bytes) throws SQLException
    {
        if (bytes.length == 0 || bytes.length % Float.BYTES != 0) throw new SQLException("无效的索引向量");
        float[] vector = new float[bytes.length / Float.BYTES];
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer().get(vector);
        return vector;
    }

    @Override
    public void close() throws SQLException
    {
        connection.close();
    }

    record Entry(CodeChunk chunk, float[] vector)
    {
    }

    record FileIndex(String path, String sha256, List<Entry> chunks, List<CodeRelation> relations)
    {
    }

    record Stats(int files, int chunks, int relations)
    {
    }

    @FunctionalInterface
    interface ChunkVisitor
    {
        void accept(CodeChunk chunk, float[] vector) throws IOException;
    }
}
