package com.docharbor.credentials;

import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;

@Configuration
@EnableAutoConfiguration
@Import({RecordRepository.class,TxService.class,CredentialService.class})
@Profile("credential-key-rotation")
public class RotateCredentialKeys {
    public static void main(String[] args) {
        try (var context = new SpringApplicationBuilder(RotateCredentialKeys.class).profiles("credential-key-rotation").web(WebApplicationType.NONE).run(args)) {
            if (!context.getEnvironment().getProperty("harbor.key-rotation-enabled", Boolean.class, false)) throw new IllegalArgumentException("必須明確指定 --harbor.key-rotation-enabled=true。");
            int batchSize = context.getEnvironment().getProperty("harbor.key-rotation-batch-size", Integer.class, 100);
            int maximumBatches = context.getEnvironment().getProperty("harbor.key-rotation-max-batches", Integer.class, 1000);
            if (maximumBatches < 1 || maximumBatches > 100000) throw new IllegalArgumentException("最大批次數必須介於 1 與 100000。");
            String projectScope = context.getEnvironment().getProperty("harbor.key-rotation-project-id");
            var service = context.getBean(CredentialService.class);
            long total = 0;
            for (int batch = 1; batch <= maximumBatches; batch++) {
                var result = service.rotateKeys(batchSize, projectScope);
                total += result.path("rotated").asLong();
                result.put("totalRotated", total).put("batch", batch);
                System.out.println(result.toString());
                if (result.path("remaining").asLong() == 0) break;
                if (batch == maximumBatches) throw new IllegalStateException("已達批次上限，已完成資料保留；請重跑以繼續處理剩餘資料。");
                if (result.path("rotated").asLong() == 0 && result.path("skipped").asLong() == 0) throw new IllegalStateException("輪替未取得進度，請檢查並行寫入的服務金鑰版本後重跑。");
            }
        }
    }
}
