-- 僅供全新資料庫的識別碼型別基準；不在既有資料庫原地轉換 TEXT 欄位。
-- 內部紀錄與關聯採 UUID，由後端產生；外部識別碼、冪等鍵及 JSONB 內容維持文字。


CREATE TABLE IF NOT EXISTS harbor_records (
    id UUID PRIMARY KEY,
    kind TEXT NOT NULL,
    project_id UUID REFERENCES harbor_records(id) DEFERRABLE INITIALLY DEFERRED,
    parent_id UUID REFERENCES harbor_records(id) DEFERRABLE INITIALLY DEFERRED,
    revision BIGINT NOT NULL DEFAULT 1 CHECK (revision > 0),
    state TEXT NOT NULL DEFAULT 'active' CHECK (state IN ('active','archived','trashed','purging','purged')),
    document_scope TEXT CHECK (document_scope IN ('project','requirement')),
    version_number INTEGER,
    trash_batch TEXT,
    deleted_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    data JSONB NOT NULL,
    CHECK (kind <> 'document' OR (parent_id IS NOT NULL AND project_id IS NOT NULL AND document_scope IS NOT NULL)),
    CHECK (kind <> 'version' OR parent_id IS NOT NULL),
    CHECK (version_number IS NULL OR version_number > 0)
);
CREATE INDEX IF NOT EXISTS records_kind_project_state_idx ON harbor_records(kind,project_id,state,updated_at DESC,id);
CREATE INDEX IF NOT EXISTS records_parent_idx ON harbor_records(parent_id,kind,state);
CREATE INDEX IF NOT EXISTS records_trash_batch_idx ON harbor_records(trash_batch) WHERE trash_batch IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS versions_published_number_idx ON harbor_records(parent_id,version_number) WHERE kind='version' AND version_number IS NOT NULL AND state <> 'purged';
CREATE TABLE IF NOT EXISTS harbor_requests (
    client_id TEXT NOT NULL, request_key TEXT NOT NULL, action TEXT NOT NULL, payload_hash TEXT NOT NULL,
    response JSONB NOT NULL, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY(client_id,request_key)
);
CREATE TABLE IF NOT EXISTS harbor_audit (
    id UUID PRIMARY KEY, client_id TEXT NOT NULL, actor_person_id TEXT, actor_name TEXT,
    actor_verified BOOLEAN NOT NULL DEFAULT FALSE CHECK (actor_verified = FALSE), action TEXT NOT NULL,
    resource_id TEXT, client_ip TEXT, peer_ip TEXT, created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS cleanup_jobs (
    id UUID PRIMARY KEY, object_keys JSONB NOT NULL, attempts INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP, completed_at TIMESTAMPTZ,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    failed_at TIMESTAMPTZ, last_error_code TEXT
);
CREATE TABLE IF NOT EXISTS attachment_refs (
    id UUID PRIMARY KEY, attachment_id UUID NOT NULL REFERENCES harbor_records(id),
    owner_id UUID NOT NULL REFERENCES harbor_records(id), state TEXT NOT NULL DEFAULT 'active',
    trash_batch TEXT, UNIQUE(attachment_id, owner_id)
);


CREATE TABLE IF NOT EXISTS credential_secrets (
    credential_id UUID PRIMARY KEY REFERENCES harbor_records(id),
    key_version TEXT NOT NULL,
    nonce TEXT NOT NULL,
    ciphertext TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS collaboration_events (
    id UUID PRIMARY KEY,
    record_id UUID NOT NULL REFERENCES harbor_records(id),
    project_id TEXT,
    person_id TEXT,
    actor_person_id TEXT,
    client_id TEXT NOT NULL,
    action TEXT NOT NULL,
    snapshot JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS collaboration_event_person_time ON collaboration_events(person_id,created_at);
CREATE UNIQUE INDEX IF NOT EXISTS daily_report_person_date ON harbor_records((data->>'personId'),(data->>'date')) WHERE kind='report' AND state IN ('active','archived');
CREATE TABLE IF NOT EXISTS signal_incidents (
    source_instance_id TEXT NOT NULL,
    incident_id TEXT NOT NULL,
    source_revision BIGINT NOT NULL CHECK(source_revision>0),
    project_id TEXT, target TEXT, project_key TEXT, monitor_state TEXT,
    issue_id UUID REFERENCES harbor_records(id) ON DELETE SET NULL,
    payload_hash TEXT NOT NULL,
    PRIMARY KEY(source_instance_id,incident_id)
);
CREATE TABLE IF NOT EXISTS signal_outbox (
    id UUID PRIMARY KEY,
    issue_id UUID REFERENCES harbor_records(id) ON DELETE SET NULL,
    payload JSONB NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    delivered_at TIMESTAMPTZ,
    status TEXT NOT NULL DEFAULT 'pending',
    lease_id TEXT, lease_until TIMESTAMPTZ, last_error TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);


CREATE TABLE IF NOT EXISTS legacy_imports (
    source_fingerprint TEXT PRIMARY KEY,
    manifest_hash TEXT NOT NULL,
    result JSONB NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE TABLE IF NOT EXISTS legacy_import_records (
    record_id UUID PRIMARY KEY REFERENCES harbor_records(id),
    source_fingerprint TEXT NOT NULL REFERENCES legacy_imports(source_fingerprint) DEFERRABLE INITIALLY DEFERRED,
    source_hash TEXT NOT NULL
);
CREATE TABLE IF NOT EXISTS legacy_source_audit (
    source_fingerprint TEXT NOT NULL REFERENCES legacy_imports(source_fingerprint) DEFERRABLE INITIALLY DEFERRED,
    source_id TEXT NOT NULL,
    source_data JSONB NOT NULL,
    actor_verified BOOLEAN NOT NULL DEFAULT FALSE CHECK(actor_verified=false),
    PRIMARY KEY(source_fingerprint,source_id)
);


CREATE OR REPLACE FUNCTION harbor_validate_parent() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE parent_kind TEXT; parent_project UUID;
BEGIN
    IF NEW.state = 'purged' THEN RETURN NEW; END IF;
    IF NEW.kind = 'document' THEN
        IF (NEW.data->>'projectId' IS NULL) = (NEW.data->>'requirementId' IS NULL) THEN
            RAISE EXCEPTION 'document requires exactly one parent' USING ERRCODE='23514';
        END IF;
        SELECT kind,project_id INTO parent_kind,parent_project FROM harbor_records WHERE id=NEW.parent_id;
        IF NEW.document_scope='project' THEN
            IF parent_kind IS DISTINCT FROM 'project' OR NEW.parent_id IS DISTINCT FROM NEW.project_id OR NEW.data->>'projectId' IS DISTINCT FROM NEW.project_id::text THEN
                RAISE EXCEPTION 'invalid project document parent' USING ERRCODE='23514';
            END IF;
        ELSIF NEW.document_scope='requirement' THEN
            IF parent_kind IS DISTINCT FROM 'requirement' OR parent_project IS DISTINCT FROM NEW.project_id OR NEW.data->>'requirementId' IS DISTINCT FROM NEW.parent_id::text THEN
                RAISE EXCEPTION 'invalid requirement document parent' USING ERRCODE='23514';
            END IF;
        ELSE RAISE EXCEPTION 'invalid document scope' USING ERRCODE='23514';
        END IF;
    ELSIF NEW.kind='version' THEN
        SELECT kind,project_id INTO parent_kind,parent_project FROM harbor_records WHERE id=NEW.parent_id;
        IF parent_kind IS DISTINCT FROM 'document' OR parent_project IS DISTINCT FROM NEW.project_id THEN
            RAISE EXCEPTION 'invalid version parent' USING ERRCODE='23514';
        END IF;
    ELSIF NEW.kind='comment' THEN
        SELECT kind,project_id INTO parent_kind,parent_project FROM harbor_records WHERE id=NEW.parent_id;
        IF parent_project IS DISTINCT FROM NEW.project_id THEN
            RAISE EXCEPTION 'invalid comment project' USING ERRCODE='23514';
        END IF;
        IF NEW.data->>'scope'='task' THEN
            IF parent_kind IS DISTINCT FROM 'task' OR NEW.data->>'taskId' IS DISTINCT FROM NEW.parent_id::text OR NEW.data->>'versionId' IS NOT NULL THEN
                RAISE EXCEPTION 'invalid task comment parent' USING ERRCODE='23514';
            END IF;
        ELSE
            IF coalesce(NEW.data->>'scope','version') <> 'version' OR parent_kind IS DISTINCT FROM 'version' OR NEW.data->>'taskId' IS NOT NULL THEN
                RAISE EXCEPTION 'invalid version comment parent' USING ERRCODE='23514';
            END IF;
        END IF;
        IF NEW.data->>'replyTo' IS NOT NULL AND NOT EXISTS (
            SELECT 1 FROM harbor_records WHERE id::text=NEW.data->>'replyTo' AND kind='comment' AND parent_id=NEW.parent_id
            AND coalesce(data->>'scope','version')=coalesce(NEW.data->>'scope','version')
        ) THEN
            RAISE EXCEPTION 'invalid reply scope or parent' USING ERRCODE='23514';
        END IF;
    END IF;
    RETURN NEW;
END $$;


DROP TRIGGER IF EXISTS harbor_parent_constraint ON harbor_records;
CREATE TRIGGER harbor_parent_constraint BEFORE INSERT OR UPDATE ON harbor_records FOR EACH ROW EXECUTE FUNCTION harbor_validate_parent();


-- 固定 U+0001 至 U+0020 字元集，保留 Java String.trim() 的既有語意。
-- Unicode escape 避免在 SQL 原檔內放入不可見控制字元；不修改已套用 migration。
CREATE OR REPLACE FUNCTION harbor_source_key(value TEXT) RETURNS TEXT LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    SELECT btrim(coalesce(value,''), U&'\0001\0002\0003\0004\0005\0006\0007\0008\0009\000A\000B\000C\000D\000E\000F\0010\0011\0012\0013\0014\0015\0016\0017\0018\0019\001A\001B\001C\001D\001E\001F\0020');
$$;


CREATE UNIQUE INDEX IF NOT EXISTS external_task_source_normalized
    ON harbor_records(project_id,harbor_source_key(data->>'sourceOrganization'),harbor_source_key(data->>'sourceNumber'))
    WHERE kind='task' AND state IN ('active','archived') AND harbor_source_key(data->>'sourceNumber')<>'';

CREATE OR REPLACE FUNCTION harbor_validate_external_source() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE organization TEXT; ticket TEXT;
BEGIN
    IF NEW.kind<>'task' THEN RETURN NEW; END IF;
    organization:=harbor_source_key(NEW.data->>'sourceOrganization');
    ticket:=harbor_source_key(NEW.data->>'sourceNumber');
    IF TG_OP='UPDATE' AND OLD.kind='task' AND NEW.project_id IS NOT DISTINCT FROM OLD.project_id
       AND organization=harbor_source_key(OLD.data->>'sourceOrganization') AND ticket=harbor_source_key(OLD.data->>'sourceNumber')
       AND ((NEW.state IN ('active','archived') AND OLD.state IN ('active','archived')) OR NEW.state NOT IN ('active','archived')) THEN
        RETURN NEW;
    END IF;
    IF NEW.state NOT IN ('active','archived') OR ticket='' THEN RETURN NEW; END IF;
    -- 同來源的建立、還原與改來源串行；來源與有效狀態均未變更時不重取鎖。
    PERFORM pg_advisory_xact_lock(hashtextextended(jsonb_build_array(NEW.project_id,organization,ticket)::text,74610));
    IF EXISTS (SELECT 1 FROM harbor_records existing WHERE existing.id<>NEW.id AND existing.kind='task'
        AND existing.state IN ('active','archived') AND existing.project_id IS NOT DISTINCT FROM NEW.project_id
        AND harbor_source_key(existing.data->>'sourceOrganization')=organization AND harbor_source_key(existing.data->>'sourceNumber')=ticket) THEN
        RAISE EXCEPTION 'external task source already exists' USING ERRCODE='23505',CONSTRAINT='external_task_source_normalized';
    END IF;
    RETURN NEW;
END $$;
DROP TRIGGER IF EXISTS harbor_external_source_constraint ON harbor_records;
CREATE TRIGGER harbor_external_source_constraint BEFORE INSERT OR UPDATE ON harbor_records
    FOR EACH ROW EXECUTE FUNCTION harbor_validate_external_source();


CREATE INDEX IF NOT EXISTS records_storage_key ON harbor_records((data->>'storageKey')) WHERE state <> 'purged';
CREATE INDEX IF NOT EXISTS records_analysis_key ON harbor_records((data->>'analysisKey')) WHERE state <> 'purged';
CREATE INDEX IF NOT EXISTS attachment_refs_owner ON attachment_refs(owner_id,state);
CREATE UNIQUE INDEX IF NOT EXISTS api_workspace_project_unique ON harbor_records(project_id) WHERE kind='api-workspace' AND state<>'purged';
CREATE INDEX IF NOT EXISTS signal_outbox_delivery_due ON signal_outbox(status,next_attempt_at);
CREATE INDEX IF NOT EXISTS signal_outbox_issue_order ON signal_outbox(issue_id,created_at,id);
CREATE INDEX IF NOT EXISTS cleanup_jobs_runnable ON cleanup_jobs(next_attempt_at,created_at,id) WHERE completed_at IS NULL AND failed_at IS NULL;
