package com.docharbor.leave;

import com.docharbor.core.Json;
import com.docharbor.core.LifecycleService;
import com.docharbor.core.RequestContext;
import com.docharbor.core.TxService;
import com.docharbor.teamwork.TeamService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LeaveController {
    private final LeaveService leaves;
    private final TeamService team;
    private final LifecycleService lifecycle;
    private final TxService tx;
    public LeaveController(LeaveService leaves, TeamService team, LifecycleService lifecycle, TxService tx) {
        this.leaves = leaves; this.team = team; this.lifecycle = lifecycle; this.tx = tx;
    }
    @GetMapping("/api/leaves")
    public ObjectNode list(@RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="25") int pageSize,
                           @RequestParam(required=false) String personId, @RequestParam(required=false) String status,
                           @RequestParam(required=false) String search) { return leaves.list(page, pageSize, personId, status, search); }
    @GetMapping("/api/leaves/{id}") public ObjectNode get(@PathVariable String id) { return leaves.get(id); }
    @PostMapping("/api/leaves") public JsonNode create(@RequestBody ObjectNode input, HttpServletRequest request) { return leaves.save(null, input, RequestContext.from(request, input)); }
    @PatchMapping("/api/leaves/{id}") public JsonNode update(@PathVariable String id, @RequestBody ObjectNode input, HttpServletRequest request) { return leaves.save(id, input, RequestContext.from(request, input)); }
    @PostMapping("/api/leaves/{id}/cancel") public JsonNode cancel(@PathVariable String id, @RequestBody ObjectNode input, HttpServletRequest request) { return leaves.cancel(id, input, RequestContext.from(request, input)); }
    @DeleteMapping("/api/leaves/{id}") public JsonNode trash(@PathVariable String id, @RequestBody ObjectNode input, HttpServletRequest request) {
        return tx.write(RequestContext.from(request, input), "leave.trash:" + id, input, () -> lifecycle.trash("leave", id, Json.revision(input)));
    }
    @GetMapping("/api/leaves/{id}/history") public JsonNode history(@PathVariable String id) { leaves.get(id); return team.history("leave", id); }
}
