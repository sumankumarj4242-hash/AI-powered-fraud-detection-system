package com.kavach;

import java.util.List;

/** Data classes. Records are immutable: "changing" one creates a new copy. */
public final class Model {
    private Model() {}

    /** Admin-adjustable importance of each fraud signal. */
    public record Weights(double amount, double geo, double device, double velocity,
                          double category, double time) {
        public static final Weights DEFAULT = new Weights(0.25, 0.20, 0.22, 0.15, 0.12, 0.06);
        public double[] toArray() { return new double[]{amount, geo, device, velocity, category, time}; }
    }

    public record Config(String algorithm, double maxSafeAmount, int flagThreshold,
                         int blockThreshold, int velocityLimit, double sensitivity, Weights weights) {
        public static final Config DEFAULT =
                new Config("ensemble", 200_000, 55, 80, 5, 1.0, Weights.DEFAULT);
    }

    /** One line of the explanation: how many score points a signal added. */
    public record Factor(String key, String label, double points) {}

    public record Transaction(
            String id, long timestamp, String customer, String account, String merchant,
            String category, String location, String device, String currency,
            double amount, double amountInr, int hour, int velocityCount,
            int riskScore, String status, List<Factor> factors,
            String review, String userResponse, String modelVersion) {

        public Transaction scored(int score, String newStatus, List<Factor> why, String version) {
            return new Transaction(id, timestamp, customer, account, merchant, category, location,
                    device, currency, amount, amountInr, hour, velocityCount,
                    score, newStatus, why, review, userResponse, version);
        }

        public Transaction withReview(String newReview) {
            return new Transaction(id, timestamp, customer, account, merchant, category, location,
                    device, currency, amount, amountInr, hour, velocityCount,
                    riskScore, status, factors, newReview, userResponse, modelVersion);
        }

        public Transaction withUserResponse(String response) {
            return new Transaction(id, timestamp, customer, account, merchant, category, location,
                    device, currency, amount, amountInr, hour, velocityCount,
                    riskScore, status, factors, review, response, modelVersion);
        }

        /** Training label: 1 = fraud, 0 = genuine, null = unknown. Analyst review beats user reply. */
        public Integer label() {
            if ("CONFIRMED_FRAUD".equals(review)) return 1;
            if ("FALSE_POSITIVE".equals(review)) return 0;
            if ("REPORTED_FRAUD".equals(userResponse)) return 1;
            if ("CONFIRMED_GENUINE".equals(userResponse)) return 0;
            return null;
        }
    }

    public record Metrics(double precision, double recall, double f1,
                          int tp, int fp, int fn, int tn, int labeled) {}

    /** A saved model: logistic regression bias and coefficients plus release information. */
    public record ModelVersion(String version, String algorithm, long createdAt, String notes,
                               double bias, List<Double> coefficients, int feedbackUsed) {}

    public record AuditEntry(long timestamp, String action, String detail) {}

    public record State(Config config, List<Transaction> transactions, List<ModelVersion> versions,
                        String activeVersion, List<AuditEntry> audit, int nextId) {}
}
