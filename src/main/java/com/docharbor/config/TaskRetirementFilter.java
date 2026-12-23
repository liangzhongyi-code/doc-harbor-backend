package com.docharbor.config;

import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 25)
public class TaskRetirementFilter extends OncePerRequestFilter {
    private final ObjectMapper mapper;
    public TaskRetirementFilter(ObjectMapper mapper) { this.mapper = mapper; }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path.equals("/api/tasks") || path.startsWith("/api/tasks/")
                || path.equals("/api/task-comments") || path.startsWith("/api/task-comments/")
                || path.matches("/api/ai-reviews/[^/]+/adopt/?")
                || path.matches("/api/reports/(?:preview/?|[^/]+/merge/?)")) {
            response.setStatus(404);
            response.setContentType("application/json;charset=UTF-8");
            mapper.writeValue(response.getOutputStream(), Json.object().set("error",
                    Json.object().put("code", "NOT_FOUND").put("message", "資源不存在。")));
            return;
        }
        chain.doFilter(request, response);
    }
}
