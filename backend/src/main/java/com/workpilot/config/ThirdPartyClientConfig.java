package com.workpilot.config;

import com.openai.client.OpenAIClientAsync;
import com.openai.client.okhttp.OpenAIOkHttpClientAsync;
import io.minio.MinioClient;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;

@Configuration
@EnableConfigurationProperties({
        AiServiceProperties.class,
        MinioProperties.class,
        QdrantProperties.class,
        EmbeddingModelProperties.class,
        OcrProperties.class,
        DoclingProperties.class,
        AsrProperties.class,
        VideoProcessingProperties.class,
        VisionSummaryProperties.class,
        MultimodalEmbeddingProperties.class
})  // 启用属性配置，确保属性配置可用，并将属性注入到相应的类中
public class ThirdPartyClientConfig {

    @Bean
    public MinioClient minioClient(MinioProperties properties) {
        return MinioClient.builder()
                .endpoint(properties.endpoint())
                .credentials(properties.accessKey(), properties.secretKey())
                .build();
    }

    @Bean(destroyMethod = "close")
    public QdrantClient qdrantClient(QdrantProperties properties) {
        return new QdrantClient(QdrantGrpcClient.newBuilder(
                properties.host(),
                properties.grpcPort(),
                properties.useTls()
        ).build());
    }

    @Bean
    public RestClient aiServiceRestClient(AiServiceProperties properties) {
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .build();
        return RestClient.builder()
                .baseUrl(properties.aiServiceBaseUrl())
                .requestFactory(new JdkClientHttpRequestFactory(httpClient))
                .build();
    }

    @Bean
    public RestClient qdrantRestClient(QdrantProperties properties) {
        String scheme = properties.useTls() ? "https" : "http";
        return RestClient.builder()
                .baseUrl("%s://%s:%d".formatted(scheme, properties.host(), properties.httpPort()))
                .build();
    }

    @Bean
    public OpenAIClientAsync embeddingClient(EmbeddingModelProperties properties) {
        return OpenAIOkHttpClientAsync.builder()
                .apiKey(properties.apiKey())
                .baseUrl(properties.baseUrl())
                .build();
    }
}
