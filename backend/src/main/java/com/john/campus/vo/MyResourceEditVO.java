package com.john.campus.vo;

import com.john.campus.enums.ResourceVisibility;
import java.util.List;

public record MyResourceEditVO(
        long resourceId, long revision, String title, String description, long fileId,
        long categoryId, String courseName, int resourceType, List<String> tags, int status,
        ResourceVisibility visibility, Long teamId) {
}
