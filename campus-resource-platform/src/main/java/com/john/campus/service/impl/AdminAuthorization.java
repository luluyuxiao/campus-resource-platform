package com.john.campus.service.impl;

import com.john.campus.common.ErrorCode;
import com.john.campus.common.LoginUser;
import com.john.campus.common.UserContextHolder;
import com.john.campus.entity.User;
import com.john.campus.exception.BusinessException;
import com.john.campus.mapper.UserMapper;
import org.springframework.stereotype.Component;

/** 后台权限同时受 Access Token 的签发角色和账号的当前权限约束。 */
@Component
public class AdminAuthorization {

    private final UserMapper userMapper;

    public AdminAuthorization(UserMapper userMapper) {
        this.userMapper = userMapper;
    }

    public LoginUser requireCurrentAdmin() {
        LoginUser loginUser = UserContextHolder.getRequired();
        if (!loginUser.isAdmin() || !userMapper.existsWithRoleAndStatus(
                loginUser.userId(), User.ROLE_ADMIN, User.STATUS_NORMAL)) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        return loginUser;
    }
}
