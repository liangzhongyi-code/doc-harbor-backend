package com.docharbor.ai;

import com.docharbor.core.Json;
import com.docharbor.core.RequestContext;
import com.docharbor.repository.RecordRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/ai-reviews")
public class ReviewController {
    private final ReviewService reviews;private final RecordRepository records;
    public ReviewController(ReviewService reviews,RecordRepository records){this.reviews=reviews;this.records=records;}
    @PostMapping("/preview") public JsonNode preview(@RequestBody ObjectNode input){return reviews.preview(Json.text(input,"versionId",80));}
    @PostMapping public JsonNode create(@RequestBody ObjectNode input,HttpServletRequest request){return reviews.create(input,RequestContext.from(request,input));}
    @GetMapping("/{id}") public JsonNode get(@PathVariable String id){return records.require("ai-review",id);}
    @PostMapping("/{id}/cancel") public JsonNode cancel(@PathVariable String id,@RequestBody ObjectNode input,HttpServletRequest request){return reviews.cancel(id,input,RequestContext.from(request,input));}
}
