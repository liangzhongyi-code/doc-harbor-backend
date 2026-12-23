package com.docharbor.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import static org.junit.jupiter.api.Assertions.*;

class DeploymentCapacityTest {
    @Configuration @EnableConfigurationProperties(HarborProperties.class) static class ConfigurationUnderTest {}
    private final ApplicationContextRunner context=new ApplicationContextRunner().withUserConfiguration(ConfigurationUnderTest.class);
    @Test void configuredPixelAndUploadLimitsAreExposedAsEffectiveValues(){
        context.withPropertyValues("harbor.max-image-pixels=12345","harbor.max-concurrent-uploads=3").run(result->{assertNull(result.getStartupFailure());var values=new ObjectMapper().valueToTree(result.getBean(HarborProperties.class));assertEquals(12345,values.path("maxImagePixels").asLong());assertEquals(3,values.path("maxConcurrentUploads").asInt());});
    }
    @Test void explicitZeroCannotSilentlyDisableOrReplaceCapacityProtection(){
        for(String key:new String[]{"max-document-bytes","max-attachment-bytes","reserved-free-bytes","max-image-pixels","max-concurrent-uploads"})context.withPropertyValues("harbor."+key+"=0").run(result->assertNotNull(result.getStartupFailure(),key));
    }
    @Test void unreasonableConcurrencyAndPixelConfigurationFailsAtStartup(){
        context.withPropertyValues("harbor.max-concurrent-uploads=2147483647").run(result->assertNotNull(result.getStartupFailure()));
        context.withPropertyValues("harbor.max-image-pixels=9223372036854775807").run(result->assertNotNull(result.getStartupFailure()));
    }
}
