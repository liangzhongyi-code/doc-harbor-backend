package com.docharbor.config;

import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "harbor")
public record HarborProperties(String publicOrigin, Set<String> allowedHosts, Set<String> allowedApiOrigins, String objectsPath,
        @DefaultValue("67108864") long maxDocumentBytes, @DefaultValue("33554432") long maxAttachmentBytes,
        @DefaultValue("134217728") long reservedFreeBytes, @DefaultValue("40000000") long maxImagePixels,
        @DefaultValue("4") int maxConcurrentUploads) {
    @ConstructorBinding
    public HarborProperties {
        if (publicOrigin == null) publicOrigin = "http://localhost:5180";
        if (allowedHosts == null) allowedHosts = Set.of("localhost:5180", "127.0.0.1:5180", "localhost:8088", "127.0.0.1:8088");
        if (allowedApiOrigins == null) allowedApiOrigins = Set.of();
        if (objectsPath == null) objectsPath = "./work/objects";
        if (maxDocumentBytes <= 0 || maxDocumentBytes > Integer.MAX_VALUE - 8 || maxAttachmentBytes <= 0 || maxAttachmentBytes > Integer.MAX_VALUE - 8) throw new IllegalArgumentException("檔案容量必須介於 1 與 2147483639 bytes。");
        if (reservedFreeBytes <= 0 || reservedFreeBytes > Long.MAX_VALUE / 4) throw new IllegalArgumentException("磁碟預留空間無效。");
        if (maxImagePixels <= 0 || maxImagePixels > 250_000_000) throw new IllegalArgumentException("圖片像素限制必須介於 1 與 250000000。");
        if (maxConcurrentUploads <= 0 || maxConcurrentUploads > 64) throw new IllegalArgumentException("同時上傳數必須介於 1 與 64。");
    }
    public HarborProperties(String publicOrigin,Set<String> allowedHosts,Set<String> allowedApiOrigins,String objectsPath,long maxDocumentBytes,long maxAttachmentBytes,long reservedFreeBytes) {
        this(publicOrigin,allowedHosts,allowedApiOrigins,objectsPath,maxDocumentBytes,maxAttachmentBytes,reservedFreeBytes,40_000_000,4);
    }
}
