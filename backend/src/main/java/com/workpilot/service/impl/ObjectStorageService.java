package com.workpilot.service.impl;

import io.minio.BucketExistsArgs;
import io.minio.MakeBucketArgs;
import io.minio.MinioClient;
import io.minio.PutObjectArgs;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.ByteArrayInputStream;

@Service
public class ObjectStorageService {
    private final MinioClient minioClient;
    private final String bucket;

    public ObjectStorageService(
            @Value("${workpilot.minio.endpoint}") String endpoint,
            @Value("${workpilot.minio.access-key}") String accessKey,
            @Value("${workpilot.minio.secret-key}") String secretKey,
            @Value("${workpilot.minio.bucket}") String bucket
    ) {
        this.minioClient = MinioClient.builder()
                .endpoint(endpoint)
                .credentials(accessKey, secretKey)
                .build();
        this.bucket = bucket;
    }

    public void upload(String objectKey, byte[] content, String contentType) {
        try {
            ensureBucket();  // 确保存储桶存在，否则创建
            minioClient.putObject(PutObjectArgs.builder()
                    .bucket(bucket)
                    .object(objectKey)
                    .stream(new ByteArrayInputStream(content), content.length, -1)
                    .contentType(contentType)
                    .build());
        } catch (Exception e) {
            throw new IllegalStateException("上传 MinIO 失败", e);
        }
    }

    private void ensureBucket() throws Exception {
        boolean exists = minioClient.bucketExists(BucketExistsArgs.builder()
                .bucket(bucket)
                .build());
        if (!exists) {
            minioClient.makeBucket(MakeBucketArgs.builder()
                    .bucket(bucket)
                    .build());
        }
    }
}
