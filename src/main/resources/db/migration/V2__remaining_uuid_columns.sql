-- 只轉換已確認為 UUID 的識別碼；非法值使整個 migration 交易失敗，不遺失來源資料。
DO $$
DECLARE
    target RECORD;
    target_schema TEXT := current_schema();
    current_type TEXT;
BEGIN
    IF target_schema IS NULL THEN
        RAISE EXCEPTION 'UUID migration requires a current schema';
    END IF;

    FOR target IN SELECT * FROM (VALUES
        ('harbor_requests','client_id'), ('harbor_requests','request_key'),
        ('harbor_records','trash_batch'), ('attachment_refs','trash_batch'),
        ('collaboration_events','project_id'), ('collaboration_events','person_id'),
        ('collaboration_events','actor_person_id'), ('harbor_audit','actor_person_id'),
        ('signal_incidents','source_instance_id'), ('signal_incidents','incident_id'),
        ('signal_incidents','project_id'), ('signal_outbox','lease_id')
    ) AS columns_to_convert(table_name,column_name)
    LOOP
        SELECT column_info.data_type INTO current_type
        FROM information_schema.columns column_info
        WHERE column_info.table_schema=target_schema
          AND column_info.table_name=target.table_name
          AND column_info.column_name=target.column_name;

        IF current_type='text' THEN
            EXECUTE format('ALTER TABLE %I.%I ALTER COLUMN %I TYPE pg_catalog.uuid USING %I::pg_catalog.uuid',
                           target_schema,target.table_name,target.column_name,target.column_name);
        ELSIF current_type IS DISTINCT FROM 'uuid' THEN
            RAISE EXCEPTION 'Unexpected type for %.%.%: %',
                            target_schema,target.table_name,target.column_name,coalesce(current_type,'missing');
        END IF;
    END LOOP;
END $$;
