package io.github.xvvx.smartbuildparameter;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpHandler;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Loopback HTTP stub standing in for the third-party system (TC-FR4 / TC-SEC-002 /
 * TC-PERF-002). Routes are registered per test; everything is bound to 127.0.0.1.
 */
final class StubServer implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService threads;
    private final String base;

    StubServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        threads = Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        });
        server.setExecutor(threads);
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    String base() {
        return base;
    }

    /** Answers {@code path} with a fixed UTF-8 body and status. */
    StubServer on(String path, int status, String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        server.createContext(path, ex -> respond(ex, status, bytes));
        return this;
    }

    StubServer on(String path, HttpHandler handler) {
        server.createContext(path, handler);
        return this;
    }

    static void respond(HttpExchange ex, int status, byte[] bytes) throws IOException {
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
