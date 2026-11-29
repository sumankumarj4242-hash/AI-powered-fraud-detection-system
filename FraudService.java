package com.kavach;

import com.kavach.Model.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Business logic. Methods are synchronized so simultaneous requests cannot corrupt data. */
public class FraudService {
    static final String USER = "Aarav Sharma", ACCOUNT = "HDFC-4829";
    static final ZoneId IST = ZoneId.of("Asia/Kolkata");
    private static final Set<String> ALGORITHMS = Set.of("ensemble", "isolation_forest", "logistic_risk");

    private final ScoringEngine engine = new ScoringEngine();
    private final DataStore store;
    private final FxService fx;

    private Config config;
    private List<Transaction> transactions;   // newest first
    private List<ModelVersion> versions;      // newest first
    private String activeVersion;
    private List<AuditEntry> audit;
    private int nextId;

    public FraudService(DataStore store, FxService fx) {
        this.store = store;
        this.fx = fx;
        State s = store.load();
        if (s == null) {
            seed();
        } else {
            config = s.config();
            transactions = new ArrayList<>(s.transactions());
            versions = new ArrayList<>(s.versions());
            activeVersion = s.activeVersion();
            audit = new ArrayList<>(s.audit());
            nextId = s.nextId();
        }
    }

    // ---------------------------------------------------------------- reading

    public synchronized Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("config", config);
        out.put("transactions", transactions);
        out.put("versions", versions);
        out.put("activeVersion", activeVersion);
        out.put("audit", audit);
        out.put("metrics", metrics());
        out.put("user", Map.of("name", USER, "account", ACCOUNT));
        return out;
    }

    public synchronized Metrics metrics() {
        int tp = 0, fp = 0, fn = 0, tn = 0;
        for (Transaction t : transactions) {
            Integer label = t.label();
            if (label == null) continue;
            boolean detected = !t.status().equals("APPROVED");
            if (label == 1) { if (detected) tp++; else fn++; }
            else { if (detected) fp++; else tn++; }
        }
        double precision = tp + fp == 0 ? 0 : (double) tp / (tp + fp);
        double recall = tp + fn == 0 ? 0 : (double) tp / (tp + fn);
        double f1 = precision + recall == 0 ? 0 : 2 * precision * recall / (precision + recall);
        return new Metrics(precision, recall, f1, tp, fp, fn, tn, tp + fp + fn + tn);
    }

    public synchronized String exportCsv() {
        StringBuilder out = new StringBuilder(
                "ID,DateTime (IST),Customer,Merchant,Category,City,Channel,Currency,Amount,Amount INR,Score,Status,Review,User Response\n");
        DateTimeFormatter format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        for (Transaction t : transactions) {
            Object[] row = {t.id(), format.format(Instant.ofEpochMilli(t.timestamp()).atZone(IST)), t.customer(),
                    t.merchant(), t.category(), t.location(), t.device(), t.currency(), t.amount(), t.amountInr(),
                    t.riskScore(), t.status(), t.review(), t.userResponse()};
            for (int i = 0; i < row.length; i++) out.append(i == 0 ? "" : ",").append(csv(row[i]));
            out.append('\n');
        }
        return out.toString();
    }

    private static String csv(Object value) {
        String s = value == null ? "" : value.toString();
        // Stop spreadsheet programs treating user text as a formula.
        if (!s.isEmpty() && "=+-@\t\r".indexOf(s.charAt(0)) >= 0) s = "'" + s;
        return "\"" + s.replace("\"", "\"\"") + "\"";
    }

    // ---------------------------------------------------------------- transactions

    public synchronized Transaction submit(Map<?, ?> body) {
        double amount = number(body, "amount", 1, 50_000_000);
        String currency = text(body, "currency", 3);
        String merchant = text(body, "merchant", 80);
        String category = choice(body, "category", ScoringEngine.CATEGORIES.keySet());
        String location = choice(body, "location", ScoringEngine.LOCATIONS.keySet());
        String device = choice(body, "device", ScoringEngine.DEVICES.keySet());
        long now = System.currentTimeMillis();
        int hour = "now".equals(String.valueOf(body.get("hour")))
                ? ZonedDateTime.now(IST).getHour()
                : (int) number(body, "hour", 0, 23);
        long recent = transactions.stream()
                .filter(t -> t.account().equals(ACCOUNT) && now - t.timestamp() < 600_000).count();
        int velocity = (int) recent + 1;
        if (Boolean.TRUE.equals(body.get("burst"))) velocity = config.velocityLimit() + 3;

        Transaction t = create(now, USER, ACCOUNT, merchant, category, location, device,
                currency, amount, hour, velocity);
        transactions.add(0, t);
        save();
        return t;
    }

    private Transaction create(long time, String customer, String account, String merchant, String category,
                               String location, String device, String currency, double amount,
                               int hour, int velocity) {
        double inr = Math.round(amount * fx.rate(currency) * 100) / 100.0;
        Transaction t = new Transaction("TXN" + (nextId++), time, customer, account, merchant, category,
                location, device, currency, amount, inr, hour, velocity, 0, "APPROVED", List.of(),
                "PENDING", null, activeVersion);
        return rescore(t);
    }

    private Transaction rescore(Transaction t) {
        ScoringEngine.Result r = engine.score(t, config, activeModel());
        return t.scored(r.score(), r.status(), r.factors(), activeVersion);
    }

    /** The customer answers an alert: "me" or "fraud". */
    public synchronized Transaction respond(String id, Map<?, ?> body) {
        String response = choice(body, "response", Set.of("me", "fraud"));
        int i = indexOf(id);
        Transaction t = transactions.get(i);
        if (!t.account().equals(ACCOUNT) || t.status().equals("APPROVED")) {
            throw new IllegalArgumentException("This transaction has no alert to answer");
        }
        t = t.withUserResponse(response.equals("me") ? "CONFIRMED_GENUINE" : "REPORTED_FRAUD");
        transactions.set(i, t);
        log("User response", id + ": " + t.userResponse());
        save();
        return t;
    }

    /** Analyst decision on a case. */
    public synchronized Transaction review(String id, Map<?, ?> body) {
        String decision = choice(body, "decision", Set.of("CONFIRMED_FRAUD", "FALSE_POSITIVE"));
        int i = indexOf(id);
        Transaction t = transactions.get(i).withReview(decision);
        transactions.set(i, t);
        log("Case review", id + ": " + decision);
        save();
        return t;
    }

    public synchronized List<Transaction> simulate(int count) {
        Random random = new Random();
        List<Transaction> added = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            Transaction t = randomTransaction(random, System.currentTimeMillis(), ZonedDateTime.now(IST).getHour());
            transactions.add(0, t);
            added.add(t);
        }
        // Keep the demo data file from growing for ever.
        while (transactions.size() > 2000) transactions.remove(transactions.size() - 1);
        save();
        return added;
    }

    private Transaction randomTransaction(Random random, long time, int hour) {
        String[][] customers = {{"Priya Nair", "ICIC-1107"}, {"Rohan Mehta", "SBIN-7731"},
                {"Sneha Iyer", "AXIS-3390"}, {"Vikram Singh", "KKBK-5562"}, {USER, ACCOUNT}};
        String[][] normal = {{"DMart Ready", "Retail"}, {"Swiggy", "Dining"}, {"IRCTC", "Travel"},
                {"Croma", "Electronics"}, {"UPI to Ananya", "UPI_IMPS"}};
        String[][] risky = {{"CoinSwap Exchange", "Crypto"}, {"LuckySpin Games", "Gaming"},
                {"Unknown Payee", "UPI_IMPS"}, {"Gold Bullion Online", "Electronics"}};
        boolean bad = random.nextDouble() < 0.28;
        String[] who = customers[random.nextInt(customers.length)];
        String[] shop = bad ? risky[random.nextInt(risky.length)] : normal[random.nextInt(normal.length)];
        String location = pick(random, bad ? new String[]{"Moscow, RU", "Lagos, NG", "Dubai, UAE", "New Delhi, DL"}
                : new String[]{"Mumbai, MH", "Mumbai, MH", "Bengaluru, KA", "New Delhi, DL"});
        String device = pick(random, bad ? new String[]{"vpn_proxy", "new_device"}
                : new String[]{"known_upi", "known_upi", "known_web", "rupay_pos"});
        double amount = bad ? 25_000 + random.nextInt(375_000) : 80 + random.nextInt(6000);
        int when = bad && random.nextBoolean() ? random.nextInt(5) : hour;
        return create(time, who[0], who[1], shop[0], shop[1], location, device, "INR", amount,
                when, bad ? 1 + random.nextInt(6) : 1);
    }

    private static String pick(Random random, String[] options) {
        return options[random.nextInt(options.length)];
    }

    // ---------------------------------------------------------------- configuration

    public synchronized Config updateConfig(Map<?, ?> body) {
        if (!(body.get("weights") instanceof Map<?, ?> w)) throw new IllegalArgumentException("weights missing");
        Weights weights = new Weights(number(w, "amount", 0.05, 0.5), number(w, "geo", 0.05, 0.5),
                number(w, "device", 0.05, 0.5), number(w, "velocity", 0.05, 0.5),
                number(w, "category", 0.05, 0.5), number(w, "time", 0.02, 0.3));
        Config next = new Config(choice(body, "algorithm", ALGORITHMS),
                number(body, "maxSafeAmount", 5000, 2_500_000),
                (int) number(body, "flagThreshold", 25, 85),
                (int) number(body, "blockThreshold", 50, 98),
                (int) number(body, "velocityLimit", 2, 25),
                number(body, "sensitivity", 0.6, 1.6), weights);
        if (next.flagThreshold() >= next.blockThreshold()) {
            throw new IllegalArgumentException("Flag threshold must be lower than the auto-block threshold");
        }
        config = next;
        log("Configuration saved", "Model " + config.algorithm() + ", flag " + config.flagThreshold()
                + ", block " + config.blockThreshold() + ", sensitivity " + config.sensitivity());
        save();
        return config;
    }

    public synchronized int rescoreAll() {
        transactions.replaceAll(this::rescore);
        log("Re-scored history", transactions.size() + " transactions");
        save();
        return transactions.size();
    }

    // ---------------------------------------------------------------- model management

    public synchronized ModelVersion train(Map<?, ?> body) {
        String algorithm = choice(body, "algorithm", ALGORITHMS);
        double rate = number(body, "learningRate", 0.01, 1.0);
        String notes = body.get("notes") instanceof String s ? s.strip() : "";
        if (notes.length() > 200) notes = notes.substring(0, 200);

        List<double[]> x = new ArrayList<>();
        List<Integer> y = new ArrayList<>();
        for (Transaction t : transactions) {
            if (t.label() == null) continue;
            x.add(engine.features(t, config));
            y.add(t.label());
        }
        if (!y.contains(0) || !y.contains(1)) {
            throw new IllegalArgumentException("Review at least one fraud case and one false positive first");
        }
        int patch = versions.stream()
                .mapToInt(v -> Integer.parseInt(v.version().substring(v.version().lastIndexOf('.') + 1)))
                .max().orElse(0) + 1;
        ModelVersion next = engine.train(activeModel(), x, y, rate, "v2.4." + patch, algorithm,
                notes.isEmpty() ? "Retrained on reviewed feedback" : notes);
        versions.add(0, next);
        deploy(next);
        log("Model deployed", next.version() + " trained on " + x.size() + " labelled cases");
        save();
        return next;
    }

    public synchronized ModelVersion activate(Map<?, ?> body) {
        String wanted = text(body, "version", 20);
        ModelVersion v = versions.stream().filter(m -> m.version().equals(wanted)).findFirst()
                .orElseThrow(() -> new NoSuchElementException("Unknown model version"));
        deploy(v);
        log("Model activated", v.version());
        save();
        return v;
    }

    private void deploy(ModelVersion v) {
        activeVersion = v.version();
        config = new Config(v.algorithm(), config.maxSafeAmount(), config.flagThreshold(),
                config.blockThreshold(), config.velocityLimit(), config.sensitivity(), config.weights());
    }

    private ModelVersion activeModel() {
        return versions.stream().filter(v -> v.version().equals(activeVersion)).findFirst().orElseThrow();
    }

    // ---------------------------------------------------------------- demo data

    public synchronized void reset() {
        seed();
    }

    private void seed() {
        config = Config.DEFAULT;
        transactions = new ArrayList<>();
        versions = new ArrayList<>(List.of(engine.initialModel()));
        activeVersion = versions.get(0).version();
        audit = new ArrayList<>();
        nextId = 10001;

        Random random = new Random(2026);
        long now = System.currentTimeMillis();
        for (int i = 70; i >= 1; i--) {
            long time = now - i * 2L * 3_600_000;   // spread over about six days
            int hour = Instant.ofEpochMilli(time).atZone(IST).getHour();
            transactions.add(0, randomTransaction(random, time, hour));
        }
        // Pre-reviewed cases so metrics and retraining work immediately. These labels are invented.
        int fraud = 0, genuine = 0;
        for (int i = transactions.size() - 1; i >= 0; i--) {
            Transaction t = transactions.get(i);
            if (t.status().equals("APPROVED")) continue;
            boolean falsePositive = (fraud + genuine) % 4 == 3;
            if (fraud + genuine >= 12) break;
            transactions.set(i, t.withReview(falsePositive ? "FALSE_POSITIVE" : "CONFIRMED_FRAUD"));
            if (falsePositive) genuine++; else fraud++;
        }
        log("System initialised", "Demo data created");
        save();
    }

    // ---------------------------------------------------------------- helpers

    private int indexOf(String id) {
        for (int i = 0; i < transactions.size(); i++) {
            if (transactions.get(i).id().equals(id)) return i;
        }
        throw new NoSuchElementException("Unknown transaction");
    }

    private void log(String action, String detail) {
        audit.add(0, new AuditEntry(System.currentTimeMillis(), action, detail));
        while (audit.size() > 50) audit.remove(audit.size() - 1);
    }

    private void save() {
        store.save(new State(config, transactions, versions, activeVersion, audit, nextId));
    }

    private static double number(Map<?, ?> body, String key, double min, double max) {
        double d;
        try {
            d = Double.parseDouble(String.valueOf(body.get(key)));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(key + " must be a number");
        }
        if (!(d >= min && d <= max)) throw new IllegalArgumentException(key + " is out of range");
        return d;
    }

    private static String text(Map<?, ?> body, String key, int maxLength) {
        if (body.get(key) instanceof String s && !s.isBlank() && s.length() <= maxLength) return s.strip();
        throw new IllegalArgumentException(key + " is missing or too long");
    }

    private static String choice(Map<?, ?> body, String key, Set<String> allowed) {
        if (body.get(key) instanceof String s && allowed.contains(s)) return s;
        throw new IllegalArgumentException("Invalid " + key);
    }
}
