package com.kavach;

import java.util.*;

/**
 * Isolation Forest anomaly detector. Each tree splits the data at random;
 * unusual points get isolated after fewer splits, so a short path means "anomaly".
 */
public final class IsolationForest {
    private record Node(int feature, double split, Node left, Node right, int size) {}

    private final List<Node> trees = new ArrayList<>();
    private final int sampleSize;

    public IsolationForest(List<double[]> data, int treeCount, int sampleSize, long seed) {
        this.sampleSize = Math.min(sampleSize, data.size());
        Random random = new Random(seed);
        int maxDepth = (int) Math.ceil(Math.log(this.sampleSize) / Math.log(2));
        for (int t = 0; t < treeCount; t++) {
            List<double[]> sample = new ArrayList<>(data);
            Collections.shuffle(sample, random);
            trees.add(build(sample.subList(0, this.sampleSize), 0, maxDepth, random));
        }
    }

    private Node build(List<double[]> rows, int depth, int maxDepth, Random random) {
        Node leaf = new Node(-1, 0, null, null, rows.size());
        if (depth >= maxDepth || rows.size() <= 1) return leaf;
        int feature = random.nextInt(rows.get(0).length);
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (double[] r : rows) {
            min = Math.min(min, r[feature]);
            max = Math.max(max, r[feature]);
        }
        if (min == max) return leaf;
        double split = min + random.nextDouble() * (max - min);
        List<double[]> left = new ArrayList<>(), right = new ArrayList<>();
        for (double[] r : rows) (r[feature] < split ? left : right).add(r);
        return new Node(feature, split, build(left, depth + 1, maxDepth, random),
                build(right, depth + 1, maxDepth, random), rows.size());
    }

    /** Anomaly score between 0 and 1; higher means more unusual. */
    public double score(double[] x) {
        double total = 0;
        for (Node node : trees) {
            int depth = 0;
            while (node.feature() >= 0) {
                node = x[node.feature()] < node.split() ? node.left() : node.right();
                depth++;
            }
            total += depth + averagePath(node.size());
        }
        return Math.pow(2, -(total / trees.size()) / averagePath(sampleSize));
    }

    private static double averagePath(int n) {
        if (n <= 1) return 0;
        if (n == 2) return 1;
        return 2 * (Math.log(n - 1) + 0.5772156649) - 2.0 * (n - 1) / n;
    }
}
