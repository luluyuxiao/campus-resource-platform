package com.john.campus.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import lombok.Setter;

/** 编辑与创建使用同一组必填资料字段，编辑额外绑定用户看到的资料版本。 */
@Getter
@Setter
public class ResourceUpdateDTO extends ResourceCreateDTO {
    @NotNull(message = "资料版本不能为空")
    @PositiveOrZero(message = "资料版本不合法")
    private Long revision;
}
