package cn.edu.sit.agent.web;

import java.io.IOException;
import java.util.List;

public interface SearchProvider
{
    String name();

    List<SearchResult> search(String query, int limit) throws IOException;
}
