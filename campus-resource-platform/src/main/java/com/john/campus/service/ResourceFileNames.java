package com.john.campus.service;

import com.john.campus.common.ErrorCode;
import com.john.campus.entity.FileInfo;
import com.john.campus.entity.Resource;
import com.john.campus.exception.BusinessException;
import java.util.Locale;
import java.util.Objects;

/** 去重共享物理文件。另一个上传者的原始文件名不属于当前资料。 */
public final class ResourceFileNames {
    private ResourceFileNames() {}

    public static String sanitize(String name) {
        if (name == null) return "";
        if (name.length() > 255) throw new BusinessException(ErrorCode.PARAM_ERROR, "文件名过长");
        String leaf = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1)
                .replaceAll("\\p{Cntrl}", "_").strip();
        return leaf.equals(".") || leaf.equals("..") ? "" : leaf;
    }

    public static String downloadName(Resource resource, FileInfo file) {
        String extension = file.getFileExt();
        String suffix = extension != null && extension.matches("[a-zA-Z0-9]{1,20}")
                ? "." + extension.toLowerCase(Locale.ROOT) : "";
        String name = resource.getDownloadName();
        if (name != null && !suffix.isEmpty() && name.toLowerCase(Locale.ROOT).endsWith(suffix)) return name;
        // NULL 标识迁移前的资料。新资料永远不会回退到共享对象的原始文件名。
        if (name == null && resource.isPublicScope() && Objects.equals(resource.getUploaderId(), file.getUploaderId())) {
            return file.getOriginalName();
        }
        return "resource-" + resource.getId() + suffix;
    }
}
