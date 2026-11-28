package com.john.campus.service;

import com.john.campus.entity.FileInfo;
import org.springframework.web.multipart.MultipartFile;

/**
 * 文件存储服务接口：计算 MD5、生成安全存储名、落盘与删除补偿。
 * 只处理物理文件本身，不做去重和数据库操作，去重与入库由 FileService 负责。
 */
public interface FileStorageService {

    /**
     * 计算文件的 32 位十六进制 MD5，用于秒传去重判断（判断逻辑在 FileService）。
     */
    String calculateMd5(MultipartFile file);

    /**
     * 从原始文件名安全提取小写扩展名；无扩展名返回空串，非字母数字字符一律剔除。
     */
    String resolveExtension(String originalFilename);

    /**
     * 将文件写入配置的存储，使用 UUID + 扩展名作为存储名。
     */
    StoredFile store(MultipartFile file, String fileExt);

    /**
     * 清理本次上传写入且确认未被引用的文件。
     */
    void delete(StoredFile stored);

    /**
     * 按文件记录中的存储类型和位置读取字节流。
     * 调用方负责在使用完毕后关闭 inputStream，避免文件句柄泄漏。
     *
     * @param fileInfo 已完成业务权限校验的文件记录
     * @return 文件输入流及实际文件大小，文件不存在或路径非法时抛出业务异常
     */
    FileResource loadAsResource(FileInfo fileInfo);

    /**
     * 写入结果，用于持久化存储名、类型和位置。
     */
    record StoredFile(String storedName, String storagePath, int storageType) {
    }

    /**
     * 读取文件结果：输入流与文件字节数，供下载模块流式返回并设置 Content-Length。
     */
    record FileResource(java.io.InputStream inputStream, long contentLength) {
    }
}
