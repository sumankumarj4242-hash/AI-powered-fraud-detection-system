import com.kavach.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;

/** End-to-end checks against a temporary server. Exits with code 1 on the first failure. */
public class SelfTest {
    static int port, passed;
    static final HttpClient client = HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build();

    public static void main(String[] args) throws Exception {
        Path db = Files.createTempDirectory("kavach").resolve("db.json");
        FxService fx = new FxService(false);
        ApiServer server = new ApiServer(new FraudService(new DataStore(db), fx), fx, Path.of("web"));
        port = server.start(0);
        try {
            run(db, fx);
            System.out.println("All " + passed + " checks passed");
        } finally {
            server.stop();
        }
    }

    static void run(Path db, FxService fx) throws Exception {
        for (String page : List.of("/", "/js/app.js", "/js/charts.js", "/css/styles.css")) {
            check(get(page).statusCode() == 200, "serves " + page);
        }
        check(get("/..%2fREADME.md").statusCode() == 404, "blocks path traversal");
        check(map(get("/api/state")).get("transactions") instanceof List<?> l && l.size() == 70, "70 seed rows");

        for (String algorithm : List.of("ensemble", "isolation_forest", "logistic_risk")) {
            post("/api/reset", "{}");
            check(post("/api/config", config(algorithm, 55, 80)).statusCode() == 200, "saves " + algorithm);
            Map<?, ?> normal = map(post("/api/transactions", tx(480, "INR", "DMart", "Retail", "Mumbai, MH", "known_upi", 14)));
            Map<?, ?> foreign = map(post("/api/transactions", tx(1800, "USD", "Gadgets", "Electronics", "Dubai, UAE", "new_device", 14)));
            Map<?, ?> crypto = map(post("/api/transactions", tx(485000, "INR", "CoinX", "Crypto", "Moscow, RU", "vpn_proxy", 3)));
            System.out.printf("  %-17s normal=%s %s | foreign=%s %s | crypto=%s %s%n", algorithm,
                    normal.get("riskScore"), normal.get("status"), foreign.get("riskScore"), foreign.get("status"),
                    crypto.get("riskScore"), crypto.get("status"));
            check("APPROVED".equals(normal.get("status")), algorithm + " approves normal payment");
            check(!"APPROVED".equals(foreign.get("status")), algorithm + " alerts on foreign high value");
            check("BLOCKED".equals(crypto.get("status")), algorithm + " blocks crypto + VPN");
        }

        post("/api/reset", "{}");
        String id = (String) map(post("/api/transactions",
                tx(485000, "INR", "CoinX", "Crypto", "Moscow, RU", "vpn_proxy", 3))).get("id");
        check(post("/api/transactions/" + id + "/respond", "{\"response\":\"fraud\"}").statusCode() == 200, "user report");
        check(post("/api/transactions/" + id + "/review", "{\"decision\":\"CONFIRMED_FRAUD\"}").statusCode() == 200, "review");
        check(post("/api/simulate", "{\"count\":8}").statusCode() == 201, "simulate");
        HttpResponse<String> trained = post("/api/model/train",
                "{\"algorithm\":\"ensemble\",\"learningRate\":0.3,\"notes\":\"test\"}");
        check("v2.4.2".equals(map(trained).get("version")), "train makes v2.4.2");
        check(post("/api/model/activate", "{\"version\":\"v2.4.1\"}").statusCode() == 200, "rollback");
        check(post("/api/rescore", "{}").statusCode() == 200, "rescore");

        check(post("/api/config", config("ensemble", 80, 60)).statusCode() == 400, "rejects flag >= block");
        check(post("/api/transactions", tx(-5, "INR", "x", "Retail", "Mumbai, MH", "known_upi", 14)).statusCode() == 400, "rejects negative amount");
        check(post("/api/transactions", "not json").statusCode() == 400, "rejects bad JSON");
        check(post("/api/transactions/NOPE/review", "{\"decision\":\"FALSE_POSITIVE\"}").statusCode() == 404, "unknown id");
        var form = HttpRequest.newBuilder(uri("/api/reset")).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString("x")).build();
        check(client.send(form, HttpResponse.BodyHandlers.ofString()).statusCode() == 415, "rejects non-JSON post");

        post("/api/transactions", tx(10, "INR", "=HYPERLINK(\\\"x\\\")", "Retail", "Mumbai, MH", "known_upi", 14));
        check(get("/api/export.csv").body().contains("\"'=HYPERLINK(\"\"x\"\")\""), "CSV neutralises formulas");

        Object before = map(get("/api/state")).get("transactions");
        String reloaded = Json.write(new FraudService(new DataStore(db), fx).state().get("transactions"));
        check(Json.write(before).equals(reloaded), "data survives restart");
    }

    static String config(String algorithm, int flag, int block) {
        return "{\"algorithm\":\"" + algorithm + "\",\"maxSafeAmount\":200000,\"flagThreshold\":" + flag
                + ",\"blockThreshold\":" + block + ",\"velocityLimit\":5,\"sensitivity\":1,\"weights\":"
                + "{\"amount\":0.25,\"geo\":0.2,\"device\":0.22,\"velocity\":0.15,\"category\":0.12,\"time\":0.06}}";
    }

    static String tx(double amount, String currency, String merchant, String category, String city, String device, int hour) {
        return "{\"amount\":" + amount + ",\"currency\":\"" + currency + "\",\"merchant\":\"" + merchant
                + "\",\"category\":\"" + category + "\",\"location\":\"" + city + "\",\"device\":\"" + device
                + "\",\"hour\":" + hour + "}";
    }

    static URI uri(String path) { return URI.create("http://localhost:" + port + path); }

    static HttpResponse<String> get(String path) throws Exception {
        return client.send(HttpRequest.newBuilder(uri(path)).build(), HttpResponse.BodyHandlers.ofString());
    }

    static HttpResponse<String> post(String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    static Map<?, ?> map(HttpResponse<String> response) { return (Map<?, ?>) Json.parse(response.body()); }

    static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError("FAILED: " + name);
        passed++;
    }
}
