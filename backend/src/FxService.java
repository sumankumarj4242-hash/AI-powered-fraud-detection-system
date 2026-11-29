package com.kavach;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;

/** Currency rates into INR, cached for 5 minutes, with built-in fallback values. */
public class FxService {
    private final boolean online;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).build();
    private Map<String, Double> rates = Map.of("INR", 1.0, "USD", 84.45, "AED", 22.99, "SGD", 62.85, "EUR", 89.10);
    private String source = "fallback";
    private long fetchedAt;

    public FxService(boolean online) { this.online = online; }

    public synchronized Map<String, Object> snapshot() {
        refresh();
        return Map.of("source", source, "ratesToInr", rates);
    }

    public synchronized double rate(String currency) {
        refresh();
        Double r = rates.get(currency);
        if (r == null) throw new IllegalArgumentException("Unsupported currency");
        return r;
    }

    private void refresh() {
        if (!online || System.currentTimeMillis() - fetchedAt < 300_000) return;
        fetchedAt = System.currentTimeMillis();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://open.er-api.com/v6/latest/INR"))
                    .timeout(Duration.ofSeconds(4)).build();
            Map<?, ?> body = (Map<?, ?>) Json.parse(client.send(request, HttpResponse.BodyHandlers.ofString()).body());
            Map<?, ?> perInr = (Map<?, ?>) body.get("rates");
            Map<String, Double> next = new LinkedHashMap<>();
            for (String code : List.of("INR", "USD", "AED", "SGD", "EUR")) {
                double value = 1.0 / ((Number) perInr.get(code)).doubleValue();
                next.put(code, Math.round(value * 100) / 100.0);
            }
            rates = next;
            source = "live-api";
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            source = "cached-fallback";
        }
    }
}
