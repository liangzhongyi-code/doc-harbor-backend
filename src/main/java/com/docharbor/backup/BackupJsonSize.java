package com.docharbor.backup;

import com.docharbor.core.ApiException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;

/**
 * 直接計算序列化的 UTF-8 位元組，超限即中止，不保留完整 JSON 字串或位元組副本。
 */
public final class BackupJsonSize {
    private BackupJsonSize() {}

    public static long requireWithin(ObjectMapper mapper,JsonNode value,long maximum){
        Counter counter=new Counter(maximum);
        try{mapper.writeValue(counter,value);return counter.count;}
        catch(IOException failure){
            for(Throwable cause=failure;cause!=null;cause=cause.getCause())if(cause instanceof LimitExceeded)throw tooLarge();
            throw new IllegalArgumentException("備份 JSON 無法序列化。",failure);
        }
    }

    private static ApiException tooLarge(){return new ApiException(413,"BACKUP_TOO_LARGE","專案文件備份超出配置，請調整容量或縮小專案。");}

    private static final class Counter extends OutputStream {
        private final long maximum;private long count;
        private Counter(long maximum){if(maximum<1)throw new IllegalArgumentException("備份容量必須為正整數。");this.maximum=maximum;}
        @Override public void write(int value)throws IOException{reserve(1);}
        @Override public void write(byte[] bytes,int offset,int length)throws IOException{reserve(length);}
        private void reserve(int length)throws IOException{if(length>maximum-count)throw new LimitExceeded();count+=length;}
    }

    private static final class LimitExceeded extends IOException {}
}
