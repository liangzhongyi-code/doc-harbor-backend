package com.docharbor.teamwork;

import com.docharbor.core.Json;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class ContactService {
    private final RecordRepository records;private final ObjectMapper mapper;
    public ContactService(RecordRepository records,ObjectMapper mapper){this.records=records;this.mapper=mapper;}
    public ObjectNode current(String projectId,String scope){
        if(projectId!=null)records.require("project",projectId);
        Instant now=Instant.now();
        List<ContactPolicy.Schedule> schedules=records.jdbc().query("SELECT id,kind,project_id,data::text FROM harbor_records WHERE kind IN ('duty','delegation') AND state='active' AND project_id IS NOT DISTINCT FROM CAST(? AS UUID) AND (CAST(? AS TEXT) IS NULL OR data->>'scope'=?) AND (data->>'startAt')::timestamptz<=? AND (data->>'endAt')::timestamptz>? ORDER BY kind,id",(rs,index)->{
            try{var data=mapper.readTree(rs.getString("data"));return new ContactPolicy.Schedule(rs.getString("id"),rs.getString("kind"),rs.getString("project_id"),data.path("scope").asText(""),data.path("personId").asText(),Json.nullable(data,"delegatePersonId"),Instant.parse(data.path("startAt").asText()),Instant.parse(data.path("endAt").asText()),data.path("status").asText(""));}catch(Exception failure){throw new IllegalStateException("值班資料格式無效。",failure);}
        },projectId,scope,scope,Timestamp.from(now),Timestamp.from(now));
        var active=new HashSet<>(records.jdbc().queryForList("SELECT id FROM harbor_records WHERE kind='person' AND state='active' AND coalesce((data->>'active')::boolean,true)",String.class));
        return Json.object().put("at",now.toString()).set("items",mapper.valueToTree(ContactPolicy.current(schedules,active,now)));
    }
}
