package com.john.campus.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.john.campus.common.ApiResponse;
import com.john.campus.common.ErrorCode;
import com.john.campus.exception.BusinessException;
import com.john.campus.service.impl.UploadSessionService;
import com.john.campus.service.impl.UploadSessionService.StartRequest;
import com.john.campus.service.impl.UploadSessionService.UploadConfig;
import com.john.campus.service.impl.UploadSessionService.UploadView;
import com.john.campus.vo.FileUploadVO;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/files/upload-sessions")
public class UploadSessionController {
    private static final int MAX_MANIFEST_REQUEST_BYTES = 16 * 1024;
    private final UploadSessionService uploads;
    private final ObjectMapper objectMapper;

    public UploadSessionController(UploadSessionService uploads, ObjectMapper objectMapper) {
        this.uploads = uploads;
        this.objectMapper = objectMapper;
    }

    @GetMapping("/config")
    public ApiResponse<UploadConfig> config() {
        return ApiResponse.success(uploads.config());
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    public ApiResponse<UploadView> start(HttpServletRequest request) throws IOException {
        byte[] input = request.getInputStream().readNBytes(MAX_MANIFEST_REQUEST_BYTES + 1);
        if (input.length > MAX_MANIFEST_REQUEST_BYTES) throw new BusinessException(ErrorCode.FILE_TOO_LARGE);
        try {
            return ApiResponse.success(uploads.start(objectMapper.readValue(input, StartRequest.class)));
        } catch (JsonProcessingException ex) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "上传清单 JSON 不合法");
        }
    }

    @GetMapping("/{id}")
    public ApiResponse<UploadView> status(@PathVariable String id) {
        return ApiResponse.success(uploads.status(id));
    }

    @PutMapping(value = "/{id}/parts/{number}", consumes = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public ApiResponse<Void> putPart(@PathVariable String id, @PathVariable int number,
                                     @RequestHeader("X-Part-SHA256") String sha256, HttpServletRequest request)
            throws IOException {
        uploads.putPart(id, number, sha256, request.getContentLengthLong(), request.getInputStream());
        return ApiResponse.success(null);
    }

    @PostMapping("/{id}/complete")
    public ApiResponse<FileUploadVO> complete(@PathVariable String id) {
        return ApiResponse.success(uploads.complete(id));
    }

    @DeleteMapping("/{id}")
    public ApiResponse<Void> cancel(@PathVariable String id) {
        uploads.cancel(id);
        return ApiResponse.success(null);
    }
}
