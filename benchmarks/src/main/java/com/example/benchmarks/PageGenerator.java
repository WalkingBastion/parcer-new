package com.example.benchmarks;

public final class PageGenerator {

    private PageGenerator() {
    }

    public static String page(int index) {
        StringBuilder builder = new StringBuilder(8192);
        builder.append("<html><head><title>Vacancy ").append(index).append("</title></head><body>")
                .append("<h1 class=\"title\">Senior Java Engineer ").append(index).append("</h1>")
                .append("<div class=\"salary\">").append(3000 + index % 50 * 100).append(" - ")
                .append(4500 + index % 50 * 100).append(" EUR</div>")
                .append("<div class=\"city\">City ").append(index % 40).append("</div>")
                .append("<ul class=\"requirements\">");
        for (int i = 0; i < 60; i++) {
            builder.append("<li>Requirement ").append(i).append(" for vacancy ").append(index)
                    .append(" with   some   extra   spacing and text</li>");
        }
        builder.append("</ul></body></html>");
        return builder.toString();
    }
}
