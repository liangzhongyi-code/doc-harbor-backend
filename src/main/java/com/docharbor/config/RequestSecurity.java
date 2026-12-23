package com.docharbor.config;

import com.docharbor.core.Json;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class RequestSecurity extends OncePerRequestFilter {
    private final HarborProperties config;private final ObjectMapper mapper;private final String csrf;
    public RequestSecurity(HarborProperties config,ObjectMapper mapper){this.config=config;this.mapper=mapper;byte[] bytes=new byte[32];new SecureRandom().nextBytes(bytes);csrf=Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);}
    public String csrfToken(){return csrf;}
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain) throws ServletException,IOException {
        response.setHeader("X-Content-Type-Options","nosniff");response.setHeader("Referrer-Policy","no-referrer");response.setHeader("Cache-Control","no-store");
        if(Set.of("GET","HEAD").contains(request.getMethod())&&Set.of("/health","/api/health/live","/api/health/ready").contains(request.getRequestURI())){chain.doFilter(request,response);return;}
        String host=request.getHeader("Host"),origin=request.getHeader("Origin");
        if(host==null||!config.allowedHosts().contains(host.toLowerCase())||(origin!=null&&!origin.equals(config.publicOrigin()))){reject(response,"來源或主機不在允許清單。");return;}
        boolean mutation=!Set.of("GET","HEAD","OPTIONS").contains(request.getMethod());
        boolean machine=request.getRequestURI().equals("/api/integrations/signal-harbor/incidents")&&request.getMethod().equals("POST");
        if(mutation&&!machine){String token=request.getHeader("X-CSRF-Token");if(!config.publicOrigin().equals(origin)||token==null||!MessageDigest.isEqual(csrf.getBytes(StandardCharsets.UTF_8),token.getBytes(StandardCharsets.UTF_8))){reject(response,"請重新載入頁面後再試。");return;}}
        chain.doFilter(request,response);
    }
    private void reject(HttpServletResponse response,String message)throws IOException{response.setStatus(403);response.setContentType("application/json;charset=UTF-8");mapper.writeValue(response.getOutputStream(),Json.object().set("error",Json.object().put("code","ORIGIN_REJECTED").put("message",message)));}
}
