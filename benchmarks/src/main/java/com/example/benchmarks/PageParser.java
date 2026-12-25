package com.example.benchmarks;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;

public final class PageParser {

    private PageParser() {
    }

    public static ParsedPage parse(String html) {
        Document document = Jsoup.parse(html);
        return new ParsedPage(
                text(document, "h1.title"),
                text(document, "div.salary"),
                text(document, "div.city"),
                document.select("ul.requirements li").size());
    }

    private static String text(Document document, String selector) {
        Element element = document.selectFirst(selector);
        return element == null ? null : element.text();
    }
}
