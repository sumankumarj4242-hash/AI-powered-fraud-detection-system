package com.kavach;

import com.sun.net.httpserver.*;
import java.io.IOException;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Executors;

/** HTTP layer: REST API under /api and the website files from the web folder. */
public class ApiServer {
    private static final Map<String, String> TYPES = Map.of(
            "html", "text/html; charset=utf-8", "css", "text/css; charset=utf-8",
            "js", "application/javascript; charset=utf-8", "svg", "image/svg+xml",
            "png", "image/png", "ico", "image/x-icon");

    private final FraudService service;
    private final FxService fx;
    private final Path webRoot;
    private HttpServer server;

    public ApiServer(FraudService service, FxService fx, Path webRoot) {
        this.service = service;
        this.fx = fx;
        this.webRoot = webRoot.toAbsolutePath().normalize();
    }

    /** Listens on this computer only. Port 0 picks a free port. Returns the port used. */
    public int start(int port) throws IOException {
       server = HttpServer.create(
    new InetSocketAddress("0.0.0.0", port), 0
);
        server.createContext("/", this::handle);
        server.setExecutor(Executors.newFixedThreadPool(8));
        server.start();
        return server.getAddress().getPort();
    }

    public void stop() {
        server.stop(0);
        ((java.util.concurrent.ExecutorService) server.getExecutor()).shutdown();
    }

    private void handle(HttpExchange ex) throws IOException {
        try (ex) {
            try {
                // Rejects requests addressed to any other host name (DNS rebinding).
                String host = ex.getRequestHeaders().getFirst("Host");
boolean allowedHost = host != null &&
    (host.equalsIgnoreCase("kavach-fraud-guard.onrender.com") ||
     host.matches("(?i)(localhost|127\\.0\\.0\\.1|\\[::1\\])(:\\d+)?"));

if (!allowedHost) {
    error(ex, 403, "Forbidden host");
    return;
} else if (ex.getRequestURI().getPath().startsWith("/api/")) {
                    api(ex);
                } else {
                    file(ex);
                }
            } catch (IllegalArgumentException e) {
                error(ex, 400, e.getMessage());
            } catch (NoSuchElementException e) {
                error(ex, 404, e.getMessage());
            } catch (RuntimeException e) {
                e.printStackTrace();
                error(ex, 500, "Internal server error");
            }
        }
    }

    private void api(HttpExchange ex) throws IOException {
        String method = ex.getRequestMethod();
        String[] p = ex.getRequestURI().getPath().substring(5).split("/");
        String route = method + " " + (p.length == 3 && p[0].equals("transactions")
                ? "transactions/{id}/" + p[2] : String.join("/", p));

        if (method.equals("GET")) {
            switch (route) {
                case "GET state" -> json(ex, 200, service.state());
                case "GET fx" -> json(ex, 200, fx.snapshot());
                case "GET export.csv" -> {
                    ex.getResponseHeaders().set("Content-Disposition",
                            "attachment; filename=\"kavach-transactions.csv\"");
                    send(ex, 200, "text/csv; charset=utf-8",
                            ("﻿" + service.exportCsv()).getBytes(StandardCharsets.UTF_8));
                }
                default -> error(ex, 404, "No such endpoint");
            }
            return;
        }
        if (!method.equals("POST")) {
            error(ex, 405, "Method not allowed");
            return;
        }
        // Requiring a JSON content type stops other websites posting forms to this server.
        String type = ex.getRequestHeaders().getFirst("Content-Type");
        if (type == null || !type.startsWith("application/json")) {
            error(ex, 415, "Content-Type must be application/json");
            return;
        }
        byte[] raw = ex.getRequestBody().readNBytes(10_001);
        if (raw.length > 10_000) {
            error(ex, 413, "Request too large");
            return;
        }
        String text = new String(raw, StandardCharsets.UTF_8);
        Object parsed = text.isBlank() ? Map.of() : Json.parse(text);
        if (!(parsed instanceof Map<?, ?> body)) throw new IllegalArgumentException("Expected a JSON object");

        switch (route) {
            case "POST transactions" -> json(ex, 201, service.submit(body));
            case "POST transactions/{id}/respond" -> json(ex, 200, service.respond(p[1], body));
            case "POST transactions/{id}/review" -> json(ex, 200, service.review(p[1], body));
            case "POST simulate" -> {
                int count = body.get("count") instanceof Number n ? n.intValue() : 8;
                if (count < 1 || count > 50) throw new IllegalArgumentException("count must be 1 to 50");
                json(ex, 201, service.simulate(count));
            }
            case "POST config" -> json(ex, 200, service.updateConfig(body));
            case "POST rescore" -> json(ex, 200, Map.of("rescored", service.rescoreAll()));
            case "POST model/train" -> json(ex, 201, service.train(body));
            case "POST model/activate" -> json(ex, 200, service.activate(body));
            case "POST reset" -> {
                service.reset();
                json(ex, 200, Map.of("ok", true));
            }
            default -> error(ex, 404, "No such endpoint");
        }
    }

    private void file(HttpExchange ex) throws IOException {
        String path = ex.getRequestURI().getPath();
        Path target = webRoot.resolve(path.equals("/") ? "index.html" : path.substring(1)).normalize();
        if (!ex.getRequestMethod().equals("GET") || !target.startsWith(webRoot) || !Files.isRegularFile(target)) {
            send(ex, 404, "text/plain; charset=utf-8", "404 Not Found".getBytes(StandardCharsets.UTF_8));
            return;
        }
        String name = target.getFileName().toString();
        String extension = name.substring(name.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
        send(ex, 200, TYPES.getOrDefault(extension, "application/octet-stream"), Files.readAllBytes(target));
    }

    private void json(HttpExchange ex, int status, Object value) throws IOException {
        send(ex, status, "application/json; charset=utf-8", Json.write(value).getBytes(StandardCharsets.UTF_8));
    }

    private void error(HttpExchange ex, int status, String message) throws IOException {
        json(ex, status, Map.of("error", String.valueOf(message)));
    }

    private void send(HttpExchange ex, int status, String type, byte[] body) throws IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.getResponseHeaders().set("Cache-Control", "no-store");
        ex.getResponseHeaders().set("X-Content-Type-Options", "nosniff");
        ex.sendResponseHeaders(status, body.length);
        ex.getResponseBody().write(body);
    }
}
