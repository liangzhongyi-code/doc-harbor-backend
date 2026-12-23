package com.docharbor.teamwork;

import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ContactController {
    private final ContactService service;
    public ContactController(ContactService service){this.service=service;}
    @GetMapping("/api/contacts") public ObjectNode current(@RequestParam(required=false)String projectId,@RequestParam(required=false)String scope){return service.current(projectId,scope);}
}
