-- 手冊導航與原文件分離；唯一索引亦保護直接資料寫入時的歸屬。
CREATE UNIQUE INDEX IF NOT EXISTS manual_library_project_idx
    ON harbor_records(project_id) WHERE kind='manual-library' AND state <> 'purged';
CREATE UNIQUE INDEX IF NOT EXISTS manual_node_document_idx
    ON harbor_records(project_id,(data->>'documentId'))
    WHERE kind='manual-node' AND state='active' AND data->>'type'='document';
