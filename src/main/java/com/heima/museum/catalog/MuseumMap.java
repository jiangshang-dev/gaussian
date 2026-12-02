package com.heima.museum.catalog;

import java.util.ArrayList;
import java.util.List;

/**
 * 一座虚构联展的平面地图。文物词条只用公开常识，正式项目换成馆方权威文本。
 */
public final class MuseumMap {

    public static final double WIDTH = 28;
    public static final double HEIGHT = 21;

    private final List<Hall> halls;
    private final List<Artifact> artifacts;
    private final List<Viewpoint> viewpoints;

    private MuseumMap(List<Hall> halls, List<Artifact> artifacts, List<Viewpoint> viewpoints) {
        this.halls = halls;
        this.artifacts = artifacts;
        this.viewpoints = viewpoints;
    }

    public static MuseumMap create() {
        List<Hall> halls = List.of(
                new Hall("bronze", "青铜厅", "hall", 0, 0, 0, 12, 9),
                new Hall("painting", "书画厅", "hall", 1, 16, 0, 28, 9),
                new Hall("ceramic", "陶瓷厅", "hall", 2, 0, 12, 12, 21),
                new Hall("link-east", "东连廊", "corridor", 3, 12, 3, 16, 6),
                new Hall("link-south", "南连廊", "corridor", 4, 4, 9, 8, 12)
        );
        List<Artifact> artifacts = List.of(
                new Artifact("houmuwu", "bronze", "后母戊鼎", "商代晚期", 9.0, 4.5,
                        "商代晚期青铜礼器，1939年出土于河南安阳殷墟，现藏中国国家博物馆。腹内壁铭文现释为“后母戊”，过去曾释作“司母戊”。"),
                new Artifact("siyang", "bronze", "四羊方尊", "商代晚期", 3.6, 7.2,
                        "商代晚期青铜礼器，1938年出土于湖南宁乡，现藏中国国家博物馆。肩部四角各铸一卷角羊头。"),
                new Artifact("goujian", "bronze", "越王勾践剑", "春秋晚期", 3.2, 2.2,
                        "春秋晚期青铜剑，1965年出土于湖北江陵望山一号墓，现藏湖北省博物馆。剑身近格处有“越王鸠浅自作用剑”铭文。"),
                new Artifact("qingming", "painting", "清明上河图", "北宋", 24.2, 4.5,
                        "北宋张择端作，绢本设色，现藏故宫博物院。画的是汴京汴河两岸的市井与虹桥。"),
                new Artifact("qianli", "painting", "千里江山图", "北宋", 19.0, 7.0,
                        "北宋王希孟作，绢本设色，现藏故宫博物院。以石青、石绿画层叠的江山。"),
                new Artifact("lanting", "painting", "兰亭序（冯承素摹本）", "东晋书迹的唐摹本", 19.2, 2.0,
                        "东晋王羲之兰亭序真迹已佚。这里指故宫博物院藏唐冯承素摹本，不能把它说成王羲之原作。"),
                new Artifact("xiaohe", "ceramic", "萧何月下追韩信梅瓶", "元青花", 8.6, 16.5,
                        "元代青花梅瓶，1950年出土于江苏江宁将军山沐英墓，现藏南京博物院。腹部绘萧何月下追韩信。"),
                new Artifact("ru", "ceramic", "汝窑天青釉碗", "北宋", 3.4, 18.2,
                        "北宋汝窑瓷器，釉色天青，常带细碎开片。故宫博物院藏有同类汝窑碗，演示不编造具体藏品编号。"),
                new Artifact("bailu", "ceramic", "粉彩百鹿尊", "清乾隆", 3.6, 13.6,
                        "清代乾隆景德镇粉彩陈设瓷，器身以粉彩绘群鹿。故宫博物院藏有乾隆粉彩百鹿尊。")
        );
        List<Viewpoint> viewpoints = new ArrayList<>();
        for (Hall hall : halls) {
            for (double x = hall.x0() + 0.5; x <= hall.x1() - 0.4; x += 1.0) {
                for (double y = hall.y0() + 0.5; y <= hall.y1() - 0.4; y += 1.0) {
                    for (int k = 0; k < 8; k++) {
                        double yaw = k * Math.PI / 4;
                        viewpoints.add(new Viewpoint(
                                hall.id() + "-" + x + "-" + y + "-" + k,
                                hall.id(),
                                hall.index(),
                                x,
                                y,
                                yaw,
                                Descriptors.structure(hall.index(), x, y, yaw),
                                Descriptors.appearance(hall.index(), x, y)
                        ));
                    }
                }
            }
        }
        return new MuseumMap(halls, artifacts, viewpoints);
    }

    public List<Hall> halls() {
        return halls;
    }

    public List<Artifact> artifacts() {
        return artifacts;
    }

    public List<Viewpoint> viewpoints() {
        return viewpoints;
    }

    public Hall hallAt(double x, double y) {
        Hall corridor = null;
        for (Hall hall : halls) {
            if (!hall.contains(x, y)) {
                continue;
            }
            if ("hall".equals(hall.kind())) {
                return hall;
            }
            corridor = hall;
        }
        if (corridor != null) {
            return corridor;
        }
        throw new IllegalArgumentException("这个位置不在馆内地图范围内");
    }

    public Hall hall(String id) {
        for (Hall hall : halls) {
            if (hall.id().equals(id)) {
                return hall;
            }
        }
        return null;
    }

    public Artifact artifact(String id) {
        if (id == null) {
            return null;
        }
        for (Artifact artifact : artifacts) {
            if (artifact.id().equals(id)) {
                return artifact;
            }
        }
        return null;
    }
}
