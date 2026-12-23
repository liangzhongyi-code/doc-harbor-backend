package com.docharbor.config;

import com.docharbor.storage.PrivateObjectStore;
import java.util.List;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * 檢查已套用遷移、待套用遷移、必要資料表與物件目錄的實際寫入能力。
 */
@Service
public class HealthReadiness {
    private static final List<String> TABLES=List.of("harbor_records","harbor_requests","harbor_audit","cleanup_jobs","attachment_refs","credential_secrets","collaboration_events","signal_incidents","signal_outbox","legacy_imports","legacy_import_records","legacy_source_audit","leave_notification_outbox","leave_daily_runs");
    private final Flyway flyway;
    private final JdbcTemplate jdbc;
    private final PrivateObjectStore objects;
    public HealthReadiness(Flyway flyway,JdbcTemplate jdbc,PrivateObjectStore objects){this.flyway=flyway;this.jdbc=jdbc;this.objects=objects;}
    public boolean ready(){
        try{
            if(!flyway.validateWithResult().validationSuccessful||flyway.info().pending().length!=0)return false;
            for(String table:TABLES)jdbc.queryForList("SELECT 1 FROM "+table+" LIMIT 0");
            return objects.writable();
        }catch(Exception failure){return false;}
    }
}
