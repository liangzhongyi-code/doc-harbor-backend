package com.docharbor.config;

import com.docharbor.content.ContentService;
import com.docharbor.content.ImageService;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class CoreConfiguration {
    @Bean UploadAdmissionFilter uploadAdmissionFilter(HarborProperties config,@Value("${MAX_CONCURRENT_BACKUPS:1}") int backups) {return new UploadAdmissionFilter(config.maxConcurrentUploads(),backups);}
    @Bean ContentService contentService(ObjectMapper mapper,HarborProperties config) {return new ContentService(mapper,config.maxDocumentBytes());}
    @Bean PrivateObjectStore privateObjectStore(HarborProperties config) {return new PrivateObjectStore(Path.of(config.objectsPath()),Math.max(config.maxDocumentBytes()*4,config.maxAttachmentBytes()),config.reservedFreeBytes());}
    @Bean ImageService imageService(HarborProperties config) {return new ImageService(config.maxAttachmentBytes(),config.maxImagePixels());}
}
