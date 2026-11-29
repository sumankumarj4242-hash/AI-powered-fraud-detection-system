package com.kavach;

import com.kavach.Model.*;
import java.util.*;

/** Turns a transaction into features, scores it with the selected model and explains the result. */
public final class ScoringEngine {
    private static final String[] KEYS = {"amount", "geo", "device", "velocity", "category", "time"};
    private static final String[] LABELS = {"Transaction amount", "Unusual location", "Risky device or channel",
            "Rapid repeat payments", "High-risk category", "Late-night timing"};

    public static final Map<String, Double> LOCATIONS = Map.of(
            "Mumbai, MH", 0.0, "Bengaluru, KA", 0.1, "New Delhi, DL", 0.12,
            "Dubai, UAE", 0.65, "Singapore, SG", 0.55, "Moscow, RU", 1.0, "Lagos, NG", 1.0);
    public static final Map<String, Double> DEVICES = Map.of(
            "known_upi", 0.0, "known_web", 0.05, "rupay_pos", 0.15, "new_device", 0.75, "vpn_proxy", 1.0);
    public static final Map<String, Double> CATEGORIES = Map.of(
            "Retail", 0.05, "Dining", 0.05, "Travel", 0.2, "Electronics", 0.45,
            "UPI_IMPS", 0.35, "Gaming", 0.65, "Crypto", 1.0);

    public record Result(int score, String status, List<Factor> factors) {}

    private final IsolationForest forest;
    private final List<double[]> trainX = new ArrayList<>();
    private final List<Integer> trainY = new ArrayList<>();

    public ScoringEngine() {
        // Synthetic, reproducible training data: mostly normal payments plus some fraud patterns.
        Random random = new Random(42);
        for (int i = 0; i < 600; i++) {
            boolean fraud = i % 8 == 0;
            double[] x = new double[6];
            for (int f = 0; f < 6; f++) {
                x[f] = fraud ? (random.nextDouble() < 0.7 ? 0.5 + random.nextDouble() * 0.5 : random.nextDouble() * 0.4)
                             : (random.nextDouble() < 0.9 ? random.nextDouble() * 0.25 : random.nextDouble() * 0.8);
            }
            trainX.add(x);
            trainY.add(fraud ? 1 : 0);
        }
        forest = new IsolationForest(trainX, 100, 256, 7);
    }

    public double[] features(Transaction t, Config c) {
        double velocity = Math.min(1.0, (double) (t.velocityCount() - 1) / Math.max(1, c.velocityLimit() - 1));
        double time = t.hour() < 5 ? 1.0 : (t.hour() >= 23 ? 0.6 : 0.0);
        return new double[]{
                Math.min(1.0, t.amountInr() / c.maxSafeAmount()),
                LOCATIONS.getOrDefault(t.location(), 0.5),
                DEVICES.getOrDefault(t.device(), 0.5),
                Math.max(0, velocity),
                CATEGORIES.getOrDefault(t.category(), 0.5),
                time};
    }

    public Result score(Transaction t, Config c, ModelVersion model) {
        double[] x = features(t, c);
        double raw = rawScore(x, c, model);
        int score = (int) Math.round(Math.max(0, Math.min(100, raw * 100 * c.sensitivity())));

        List<Factor> factors = new ArrayList<>();
        // Hard business rules: always raise at least an alert.
        if (t.amountInr() > c.maxSafeAmount() && score < c.flagThreshold()) {
            factors.add(new Factor("rule_amount", "Above high-value limit", c.flagThreshold() - score));
            score = c.flagThreshold();
        }
        if (t.velocityCount() > c.velocityLimit() && score < c.flagThreshold()) {
            factors.add(new Factor("rule_velocity", "Velocity limit exceeded", c.flagThreshold() - score));
            score = c.flagThreshold();
        }
        // Explanation by occlusion: remove one signal and see how far the score falls.
        for (int i = 0; i < x.length; i++) {
            double[] without = x.clone();
            without[i] = 0;
            double points = (raw - rawScore(without, c, model)) * 100 * c.sensitivity();
            if (points >= 0.5) factors.add(new Factor(KEYS[i], LABELS[i], Math.round(points * 10) / 10.0));
        }
        factors.sort(Comparator.comparingDouble(Factor::points).reversed());

        String status = score >= c.blockThreshold() ? "BLOCKED"
                : score >= c.flagThreshold() ? "FLAGGED" : "APPROVED";
        return new Result(score, status, factors);
    }

    private double rawScore(double[] x, Config c, ModelVersion model) {
        return switch (c.algorithm()) {
            case "logistic_risk" -> logistic(x, c, model);
            case "isolation_forest" -> anomaly(x, c);
            default -> 0.4 * logistic(x, c, model) + 0.4 * weighted(x, c) + 0.2 * anomaly(x, c);
        };
    }

    /** Admin weight relative to its default, so moving a slider scales that signal. */
    private static double[] adjusted(double[] x, Config c) {
        double[] w = c.weights().toArray(), d = Weights.DEFAULT.toArray(), out = new double[x.length];
        for (int i = 0; i < x.length; i++) out[i] = x[i] * w[i] / d[i];
        return out;
    }

    private double logistic(double[] x, Config c, ModelVersion model) {
        double[] a = adjusted(x, c);
        double z = model.bias();
        for (int i = 0; i < a.length; i++) z += model.coefficients().get(i) * a[i];
        return sigmoid(z);
    }

    private double weighted(double[] x, Config c) {
        double[] w = c.weights().toArray();
        double sum = 0, total = 0;
        for (int i = 0; i < x.length; i++) {
            sum += w[i] * x[i];
            total += w[i];
        }
        return Math.min(1.0, 1.35 * sum / total);
    }

    private double anomaly(double[] x, Config c) {
        double[] a = adjusted(x, c);
        for (int i = 0; i < a.length; i++) a[i] = Math.min(1.0, a[i]);
        return Math.max(0, Math.min(1.0, (forest.score(a) - 0.40) / 0.30));
    }

    private static double sigmoid(double z) { return 1 / (1 + Math.exp(-z)); }

    /**
     * Logistic regression by gradient descent, starting from the current model.
     * Reviewed cases count 8 times as much as a synthetic example.
     */
    public ModelVersion train(ModelVersion current, List<double[]> feedbackX, List<Integer> feedbackY,
                              double learningRate, String version, String algorithm, String notes) {
        double bias = current.bias();
        double[] w = current.coefficients().stream().mapToDouble(Double::doubleValue).toArray();
        for (int epoch = 0; epoch < 300; epoch++) {
            double[] grad = new double[w.length];
            double gradBias = 0, total = 0;
            int base = trainX.size();
            for (int n = 0; n < base + feedbackX.size(); n++) {
                boolean isBase = n < base;
                double[] x = isBase ? trainX.get(n) : feedbackX.get(n - base);
                int y = isBase ? trainY.get(n) : feedbackY.get(n - base);
                double sample = isBase ? 1 : 8;
                double z = bias;
                for (int i = 0; i < w.length; i++) z += w[i] * x[i];
                double error = (sigmoid(z) - y) * sample;
                gradBias += error;
                for (int i = 0; i < w.length; i++) grad[i] += error * x[i];
                total += sample;
            }
            bias -= learningRate * gradBias / total;
            for (int i = 0; i < w.length; i++) w[i] -= learningRate * grad[i] / total;
        }
        return new ModelVersion(version, algorithm, System.currentTimeMillis(), notes, bias,
                Arrays.stream(w).boxed().toList(), feedbackX.size());
    }

    public ModelVersion initialModel() {
        ModelVersion blank = new ModelVersion("v0", "ensemble", 0, "", -3.0,
                List.of(1.0, 1.0, 1.0, 1.0, 1.0, 1.0), 0);
        return train(blank, List.of(), List.of(), 0.5, "v2.4.1", "ensemble", "Initial model");
    }
}
