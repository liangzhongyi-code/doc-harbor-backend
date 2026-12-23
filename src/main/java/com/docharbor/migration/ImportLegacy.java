package com.docharbor.migration;

import com.docharbor.config.CoreConfiguration;
import com.docharbor.config.HarborProperties;
import com.docharbor.repository.RecordRepository;
import java.nio.file.Path;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration
@EnableAutoConfiguration
@EnableConfigurationProperties(HarborProperties.class)
@Import({CoreConfiguration.class,RecordRepository.class,LegacyImportService.class})
@Profile("legacy-import")
public class ImportLegacy {
    public static void main(String[] args){
        try(var context=new SpringApplicationBuilder(ImportLegacy.class).profiles("legacy-import").web(WebApplicationType.NONE).run(args)){
            if(!context.getEnvironment().getProperty("harbor.legacy-import-enabled",Boolean.class,false))throw new IllegalArgumentException("必須明確指定 --harbor.legacy-import-enabled=true。");
            String path=context.getEnvironment().getRequiredProperty("harbor.legacy-manifest");
            System.out.println(context.getBean(LegacyImportService.class).importManifest(Path.of(path)).toPrettyString());
        }
    }
}
