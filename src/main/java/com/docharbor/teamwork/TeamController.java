package com.docharbor.teamwork;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.core.TaskRetirement;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.ArrayList;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api")
public class TeamController {
    private static final String COLLECTIONS="/{collection:reports|environments|releases|duties|delegations|issues}";
    private static final Map<String,String> KINDS=Map.of("reports","report","environments","environment","releases","release","duties","duty","delegations","delegation","issues","issue");
    private final TeamService team;
    private final RecordRepository records;
    private final LifecycleService lifecycle;
    private final TxService tx;
    public TeamController(TeamService team,RecordRepository records,LifecycleService lifecycle,TxService tx){this.team=team;this.records=records;this.lifecycle=lifecycle;this.tx=tx;}
    @GetMapping("/reports/days") public JsonNode reportDays(@RequestParam(required=false) String projectId,@RequestParam(required=false) String search,@RequestParam(required=false) String personId,@RequestParam(required=false) String date,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="25") int pageSize){
        if(projectId!=null)records.require("project",projectId);
        return team.reportDays(projectId,search,personId,date,page,pageSize);
    }
    @GetMapping(COLLECTIONS) public JsonNode list(@PathVariable String collection,@RequestParam(required=false) String projectId,@RequestParam(required=false) String search,@RequestParam(required=false) String personId,@RequestParam(required=false) String assigneeId,@RequestParam(required=false) String date,@RequestParam(required=false) String status,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="50") int pageSize){
        if(projectId!=null)records.require("project",projectId);
        if(collection.equals("reports"))return team.reports(projectId,search,personId,date,assigneeId,status,page,pageSize);
        if(collection.equals("releases"))return team.releases(projectId,search,date,status,page,pageSize);
        ObjectNode response=records.list(KINDS.get(collection),projectId,null,null,search,page,pageSize);
        // 篩選由查詢層處理，總筆數與頁碼維持一致。
        if(personId!=null||assigneeId!=null||date!=null||status!=null){
            var params=new ArrayList<Object>();StringBuilder where=new StringBuilder("kind=? AND state IN ('active','archived')");params.add(KINDS.get(collection));
            if(projectId!=null){where.append(" AND project_id=?");params.add(projectId);}
            for(var filter:Map.of("personId",personId==null?"":personId,"assigneeId",assigneeId==null?"":assigneeId,"date",date==null?"":date,"status",status==null?"":status).entrySet()){if(!filter.getValue().isBlank()){where.append(" AND data->>?=?");params.add(filter.getKey());params.add(filter.getValue());}}
            if(search!=null&&!search.isBlank()){where.append(" AND (coalesce(data->>'title','') ILIKE ? ESCAPE '~' OR coalesce(data->>'name','') ILIKE ? ESCAPE '~')");String query="%"+search.replace("~","~~").replace("%","~%").replace("_","~_")+"%";params.add(query);params.add(query);}
            long total=records.jdbc().queryForObject("SELECT count(*) FROM harbor_records WHERE "+where,Long.class,params.toArray());int size=Math.max(1,Math.min(100,pageSize));int current=Math.max(1,page);params.add(size);params.add((current-1)*size);
            var ids=records.jdbc().queryForList("SELECT id FROM harbor_records WHERE "+where+" ORDER BY updated_at DESC,id LIMIT ? OFFSET ?",String.class,params.toArray());response=Json.object().put("total",total).put("page",current).put("pageSize",size);var items=response.putArray("items");for(String id:ids)items.add(records.require(KINDS.get(collection),id));
        }
        if(collection.equals("issues")){
            var items=response.withArray("items");
            for(int index=0;index<items.size();index++)items.set(index,team.projectSignalStatus((ObjectNode)items.get(index)));
        }
        return TaskRetirement.publicPage(response);
    }
    @GetMapping(COLLECTIONS+"/{id}") public JsonNode get(@PathVariable String collection,@PathVariable String id){ObjectNode row=records.require(KINDS.get(collection),id);String project=Json.nullable(row,"ownerProjectId");if(project!=null)records.require("project",project);return TaskRetirement.publicData(collection.equals("issues")?team.projectSignalStatus(row):row);}
    @PostMapping(COLLECTIONS) public JsonNode create(@PathVariable String collection,@RequestBody ObjectNode body,HttpServletRequest request){return TaskRetirement.publicData(team.save(KINDS.get(collection),null,body,RequestContext.from(request,body)));}
    @PatchMapping(COLLECTIONS+"/{id}") public JsonNode update(@PathVariable String collection,@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){return TaskRetirement.publicData(team.save(KINDS.get(collection),id,body,RequestContext.from(request,body)));}
    @DeleteMapping(COLLECTIONS+"/{id}") public JsonNode trash(@PathVariable String collection,@PathVariable String id,@RequestBody ObjectNode body,HttpServletRequest request){String kind=KINDS.get(collection);return TaskRetirement.publicData(tx.write(RequestContext.from(request,body),kind+".trash:"+id,body,()->lifecycle.trash(kind,id,Json.revision(body))));}
    @GetMapping(COLLECTIONS+"/{id}/history") public JsonNode history(@PathVariable String collection,@PathVariable String id){records.require(KINDS.get(collection),id);return team.history(KINDS.get(collection),id);}
}
