package com.docharbor.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServlet;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotationAwareOrderComparator;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class RequestAdmissionOrderTest {
    @Test void invalidOriginIsRejectedBeforeBusyBackupAdmission()throws Exception {
        var config=new HarborProperties("http://localhost:5180",Set.of("localhost:5180"),Set.of(),"work/test",1024,1024,1);
        var admission=new UploadAdmissionFilter(1);
        var security=new RequestSecurity(config,new ObjectMapper());
        List<Filter> filters=new ArrayList<>(List.of(admission,security));
        AnnotationAwareOrderComparator.sort(filters);
        admission.doFilter(new MockHttpServletRequest("GET","/api/projects/one/export"),new MockHttpServletResponse(),(request,response)->{
            var invalid=new MockHttpServletRequest("POST","/api/import-backup");
            invalid.addHeader("Host","localhost:5180");invalid.addHeader("Origin","https://wrong.example");
            var rejected=new MockHttpServletResponse();
            new MockFilterChain(new HttpServlet(){},filters.toArray(Filter[]::new)).doFilter(invalid,rejected);
            assertEquals(403,rejected.getStatus());
            assertEquals("nosniff",rejected.getHeader("X-Content-Type-Options"));
            var valid=new MockHttpServletRequest("POST","/api/import-backup");
            valid.addHeader("Host","localhost:5180");valid.addHeader("Origin","http://localhost:5180");valid.addHeader("X-CSRF-Token",security.csrfToken());
            var busy=new MockHttpServletResponse();
            new MockFilterChain(new HttpServlet(){},filters.toArray(Filter[]::new)).doFilter(valid,busy);
            assertEquals(429,busy.getStatus());
        });
    }
}
