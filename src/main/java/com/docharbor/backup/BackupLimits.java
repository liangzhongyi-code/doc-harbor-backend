package com.docharbor.backup;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 單一專案文件 JSON 備份採有限容量；大型封裝與整站備份另列候選。
 */
@Component
public record BackupLimits(long maxBytes,long maxOriginalBytes,int maxEntries) {
    public BackupLimits(@Value("${MAX_BACKUP_BYTES:67108864}") long maxBytes,
                        @Value("${MAX_BACKUP_ORIGINAL_BYTES:41943040}") long maxOriginalBytes,
                        @Value("${MAX_BACKUP_ENTRIES:10000}") int maxEntries){
        if(maxBytes<1||maxBytes>512L*1024*1024||maxOriginalBytes<1||maxOriginalBytes>maxBytes||maxEntries<1||maxEntries>100000)throw new IllegalArgumentException("專案備份容量配置無效。");
        this.maxBytes=maxBytes;this.maxOriginalBytes=maxOriginalBytes;this.maxEntries=maxEntries;
    }
}
