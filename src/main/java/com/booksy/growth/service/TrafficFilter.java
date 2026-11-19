package com.booksy.growth.service;

import java.util.List;
import java.util.Locale;

/** Which requests are machines. Conservative on purpose: a human wrongly dropped is a lost sale for nobody. */
public final class TrafficFilter {

    private static final List<String> BOT_MARKERS = List.of(
            "bot", "crawl", "spider", "slurp", "headless", "phantomjs", "puppeteer", "playwright", "selenium",
            "lighthouse", "pagespeed", "curl/", "wget/", "python-requests", "python-urllib", "httpclient",
            "okhttp", "go-http-client", "java/", "libwww", "scrapy", "axios/", "node-fetch", "facebookexternalhit",
            "whatsapp", "telegrambot", "preview", "monitor", "uptime", "pingdom", "statuscake");

    private TrafficFilter() {}

    /**
     * @return a reason code ("bot"), or null for what looks like a person
     * @param webdriver the page's {@code navigator.webdriver} as the client reported it
     * @param prefetch  true when the request carries a prefetch/prerender purpose header
     */
    public static String machineReason(String userAgent, boolean webdriver, boolean prefetch) {
        if (prefetch) return "prefetch";
        if (userAgent == null || userAgent.isBlank()) return "bot";
        if (webdriver) return "bot";
        String ua = userAgent.toLowerCase(Locale.ROOT);
        for (String m : BOT_MARKERS) {
            if (ua.contains(m)) return "bot";
        }
        return null;
    }
}
