package com.docharbor.core;

import com.docharbor.config.HarborProperties;
import com.docharbor.repository.RecordRepository;
import com.docharbor.storage.PrivateObjectStore;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
public class ObjectCleanup implements AutoCloseable {
    private static final Logger LOG=LoggerFactory.getLogger(ObjectCleanup.class);
    private static final int MAX_ATTEMPTS=8;
    private static final int ORPHAN_BATCH_SIZE=10_000;
    private final RecordRepository records;
    private final PrivateObjectStore objects;
    private final ObjectMapper mapper;
    private final Path root;
    private final ReentrantLock sweepLock=new ReentrantLock();
    private DirectoryStream<Path> orphanEntries;
    private Iterator<Path> orphanIterator;

    public ObjectCleanup(RecordRepository records,PrivateObjectStore objects,ObjectMapper mapper,HarborProperties config){
        this.records=records;this.objects=objects;this.mapper=mapper;
        this.root=Path.of(config.objectsPath()).toAbsolutePath().normalize();
    }

    @Scheduled(initialDelay=60000,fixedDelay=60000)
    public void sweep(){
        if(!sweepLock.tryLock())return;
        try{
            try{cleanJobs();}catch(RuntimeException failure){LOG.warn("Object cleanup queue unavailable; category={}",failure.getClass().getSimpleName());}
            try{scanOrphans();}catch(IOException|RuntimeException failure){
                closeScan();LOG.warn("Object cleanup scan unavailable; category={}",failure.getClass().getSimpleName());
            }
        }finally{sweepLock.unlock();}
    }

    private void cleanJobs(){
        records.jdbc().update("UPDATE cleanup_jobs SET failed_at=CURRENT_TIMESTAMP,last_error_code=COALESCE(last_error_code,'RETRY_LIMIT') WHERE completed_at IS NULL AND failed_at IS NULL AND attempts>=?",MAX_ATTEMPTS);
        var jobs=records.jdbc().queryForList("SELECT id,object_keys::text,attempts FROM cleanup_jobs WHERE completed_at IS NULL AND failed_at IS NULL AND attempts<? AND created_at<CURRENT_TIMESTAMP-INTERVAL '1 hour' AND next_attempt_at<=CURRENT_TIMESTAMP ORDER BY created_at,id LIMIT 50",MAX_ATTEMPTS);
        int completed=0,retried=0,failed=0;
        for(var job:jobs){
            Outcome outcome=process(job);
            switch(outcome){case COMPLETE->completed++;case RETRY->retried++;case FAILED->failed++;case SKIPPED->{}}
        }
        if(!jobs.isEmpty())LOG.info("Object cleanup batch completed={}; retry={}; quarantined={}",completed,retried,failed);
    }

    private Outcome process(Map<String,Object> job){
        String id=job.get("id").toString();int attempts=((Number)job.get("attempts")).intValue();JsonNode keys;
        try{keys=mapper.readTree((String)job.get("object_keys"));}
        catch(JsonProcessingException failure){return recordFailure(id,attempts,true,"INVALID_PAYLOAD");}
        if(keys==null||!keys.isArray())return recordFailure(id,attempts,true,"INVALID_PAYLOAD");
        for(JsonNode key:keys)if(!key.isTextual()||!key.textValue().matches("[a-f0-9]{32}\\.bin"))return recordFailure(id,attempts,true,"INVALID_PAYLOAD");
        try{
            for(JsonNode key:keys)if(!referenced(key.textValue()))objects.delete(key.textValue());
            int updated=records.jdbc().update("UPDATE cleanup_jobs SET completed_at=CURRENT_TIMESTAMP,last_error_code=NULL WHERE id=? AND completed_at IS NULL AND failed_at IS NULL AND attempts=?",id,attempts);
            return updated==1?Outcome.COMPLETE:Outcome.SKIPPED;
        }catch(RuntimeException failure){return recordFailure(id,attempts,false,"DELETE_FAILED");}
    }

    private Outcome recordFailure(String id,int attempts,boolean invalid,String code){
        boolean exhausted=invalid||attempts+1>=MAX_ATTEMPTS;
        long delaySeconds=Math.min(3600L,60L<<Math.min(attempts,6));
        int updated=records.jdbc().update("UPDATE cleanup_jobs SET attempts=attempts+1,next_attempt_at=CURRENT_TIMESTAMP+(? * INTERVAL '1 second'),failed_at=CASE WHEN ? THEN CURRENT_TIMESTAMP ELSE NULL END,last_error_code=? WHERE id=? AND completed_at IS NULL AND failed_at IS NULL AND attempts=?",delaySeconds,exhausted,code,id,attempts);
        return updated==0?Outcome.SKIPPED:exhausted?Outcome.FAILED:Outcome.RETRY;
    }

    /**
     * 跨批保留目錄游標；一輪走完才重開，避免大量近期或引用物件遮住後面的孤兒。
     */
    private void scanOrphans()throws IOException{
        if(orphanEntries==null){orphanEntries=Files.newDirectoryStream(root);orphanIterator=orphanEntries.iterator();}
        int examined=0,deleted=0,failures=0;
        while(examined<ORPHAN_BATCH_SIZE&&orphanIterator.hasNext()){
            Path path=orphanIterator.next();examined++;
            try{
                if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))continue;
                if(Duration.between(Files.getLastModifiedTime(path,LinkOption.NOFOLLOW_LINKS).toInstant(),Instant.now()).compareTo(Duration.ofHours(24))<0)continue;
                String name=path.getFileName().toString();
                if(name.matches("[a-f0-9]{32}\\.bin")&&!referenced(name)){objects.delete(name);deleted++;}
                else if(name.matches("\\.upload-[a-f0-9]{32}\\.bin")&&Files.deleteIfExists(path))deleted++;
            }catch(IOException|RuntimeException failure){failures++;}
        }
        if(!orphanIterator.hasNext())closeScan();
        if(deleted>0||failures>0)LOG.info("Object cleanup orphan scan examined={}; deleted={}; failures={}",examined,deleted,failures);
    }

    private boolean referenced(String key){
        Long count=records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE state<>'purged' AND (data->>'storageKey'=? OR data->>'analysisKey'=?)",Long.class,key,key);
        return count==null||count>0;
    }

    private void closeScan(){
        if(orphanEntries!=null)try{orphanEntries.close();}catch(IOException failure){LOG.warn("Object cleanup directory cursor could not close.");}
        orphanEntries=null;orphanIterator=null;
    }

    @Override
    @PreDestroy
    public void close(){sweepLock.lock();try{closeScan();}finally{sweepLock.unlock();}}

    private enum Outcome {COMPLETE,RETRY,FAILED,SKIPPED}
}
