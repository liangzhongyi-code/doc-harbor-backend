package com.docharbor.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * 在來源驗證後、內容解析前限制上傳及備份；名額保留到同步回應寫出完成。
 */
@Order(Ordered.HIGHEST_PRECEDENCE + 30)
public class UploadAdmissionFilter extends OncePerRequestFilter {
    private static final PathPattern API=PathPatternParser.defaultInstance.parse("/api/**");
    private static final PathPattern IMPORT=PathPatternParser.defaultInstance.parse("/api/import-backup");
    private static final PathPattern EXPORT=PathPatternParser.defaultInstance.parse("/api/projects/{id}/export");
    private final Semaphore slots;
    private final Semaphore backupSlots;
    public UploadAdmissionFilter(int maximum) {this(maximum,1);}
    public UploadAdmissionFilter(int maximum,int maximumBackups) {
        if(maximum<1||maximum>64)throw new IllegalArgumentException("上傳並行限制無效。");
        if(maximumBackups<1||maximumBackups>4)throw new IllegalArgumentException("備份並行限制必須介於 1 與 4。");
        slots=new Semaphore(maximum);backupSlots=new Semaphore(maximumBackups);
    }
    @Override protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException {
        String type=request.getContentType();
        var path=RequestPath.parse(request.getRequestURI(),request.getContextPath()).pathWithinApplication();
        boolean multipart=type!=null&&type.toLowerCase(Locale.ROOT).startsWith("multipart/")&&API.matches(path);
        boolean importing=request.getMethod().equals("POST")&&IMPORT.matches(path);
        boolean exporting=(request.getMethod().equals("GET")||request.getMethod().equals("HEAD"))&&EXPORT.matches(path);
        boolean backup=importing||exporting,upload=multipart||importing;
        if(!upload&&!backup){chain.doFilter(request,response);return;}
        if(backup&&!backupSlots.tryAcquire()){busy(response,"BACKUP_BUSY","同時備份數已達上限，請稍後重試。");return;}
        try{
            if(upload&&!slots.tryAcquire()){busy(response,"UPLOAD_BUSY","同時上傳數已達上限，請稍後重試。");return;}
            try{chain.doFilter(request,response);}finally{if(upload)slots.release();}
        }finally{if(backup)backupSlots.release();}
    }
    private void busy(HttpServletResponse response,String code,String message)throws IOException{
        response.setStatus(429);response.setHeader("Retry-After","1");response.setHeader("Cache-Control","no-store");response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"error\":{\"code\":\""+code+"\",\"message\":\""+message+"\"}}");
    }
}
