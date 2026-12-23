package cn.edu.sit.agent.web;

public record FetchResult(String url, String title, String text, boolean truncated)
{
}
