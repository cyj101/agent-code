package cn.edu.sit.agent.web;

import java.io.IOException;

public interface PageFetcher
{
    FetchResult fetchPage(String url, int maxChars) throws IOException;
}
