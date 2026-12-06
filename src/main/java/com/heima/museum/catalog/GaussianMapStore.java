package com.heima.museum.catalog;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * 启动时读取 museum.gaussian-map-dir 指向的 ply 和特征文件。
 */
@Slf4j
@Component
public class GaussianMapStore {

    private final GaussianMapFiles.Summary summary;

    public GaussianMapStore(@Value("${museum.gaussian-map-dir:maps/result}") String directory) {
        this.summary = GaussianMapFiles.load(Path.of(directory));
        if (summary.present()) {
            log.info("已读取高斯地图 {}，{} 个基元，特征维度 {}", summary.hallName(), summary.gaussians(), summary.featureDim());
        } else {
            log.warn("高斯地图未就绪：{}", summary.note());
        }
    }

    public GaussianMapFiles.Summary summary() {
        return summary;
    }
}
