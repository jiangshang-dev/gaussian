package com.heima.museum.dto;

import java.util.List;

public record MuseumMapView(double width, double height, List<HallView> halls, List<ArtifactView> artifacts) {

    public record HallView(String id, String name, String kind, double x0, double y0, double x1, double y1) {
    }

    public record ArtifactView(String id, String hallId, String name, String era, double x, double y, String summary) {
    }
}
