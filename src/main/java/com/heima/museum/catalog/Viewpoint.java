package com.heima.museum.catalog;

public record Viewpoint(String id, String hallId, int hallIndex, double x, double y, double yaw,
                        double[] structure, double[] appearance) {
}
