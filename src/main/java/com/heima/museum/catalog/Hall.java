package com.heima.museum.catalog;

public record Hall(String id, String name, String kind, int index, double x0, double y0, double x1, double y1) {

    public boolean contains(double x, double y) {
        return x >= x0 && x <= x1 && y >= y0 && y <= y1;
    }
}
