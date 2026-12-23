package com.docharbor.config;

import java.io.IOException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import static org.junit.jupiter.api.Assertions.*;

class UploadAdmissionFilterTest {
    @Test void mvcEquivalentEncodedAndMatrixPathsCannotBypassBackupCapacity()throws Exception{
        var filter=new UploadAdmissionFilter(4);
        filter.doFilter(new MockHttpServletRequest("GET","/api/projects/one/export"),new MockHttpServletResponse(),(request,response)->{
            for(String path:new String[]{"/api/projects/one/export;x=y","/api/projects/one/%65xport","/api/import-backup;x=y","/api/%69mport-backup"}){
                String method=path.contains("projects")?"GET":"POST";
                var rejected=new MockHttpServletResponse();
                filter.doFilter(new MockHttpServletRequest(method,path),rejected,(nestedRequest,nestedResponse)->fail("MVC 等價路徑不可略過備份名額："+path));
                assertEquals(429,rejected.getStatus(),path);
            }
        });
    }
    @Test void backupExportAndImportShareSlotUntilResponseHasBeenWritten()throws Exception{
        var filter=new UploadAdmissionFilter(4);var exported=new MockHttpServletRequest("GET","/api/projects/one/export");
        var imported=new MockHttpServletRequest("POST","/api/import-backup");var rejected=new MockHttpServletResponse();
        filter.doFilter(exported,new MockHttpServletResponse(),(request,response)->{
            response.getWriter().write("response serialization started");
            filter.doFilter(imported,rejected,(nestedRequest,nestedResponse)->fail("備份寫出完成前必須保留名額"));
            response.getWriter().write("response serialization completed");
        });
        assertEquals(429,rejected.getStatus());assertTrue(rejected.getContentAsString().contains("BACKUP_BUSY"));
        var accepted=new MockHttpServletResponse();filter.doFilter(imported,accepted,(request,response)->response.setContentType("accepted"));assertEquals("accepted",accepted.getContentType());
    }
    @Test void failedExportReleasesBackupSlotAndDoesNotConsumeOrdinaryUploadCapacity()throws Exception{
        var filter=new UploadAdmissionFilter(1);var exported=new MockHttpServletRequest("HEAD","/api/projects/one/export");
        assertThrows(IOException.class,()->filter.doFilter(exported,new MockHttpServletResponse(),(request,response)->{
            var accepted=new MockHttpServletResponse();filter.doFilter(upload(),accepted,(nestedRequest,nestedResponse)->nestedResponse.setContentType("accepted"));assertEquals("accepted",accepted.getContentType());
            throw new IOException("response write interrupted");
        }));
        var accepted=new MockHttpServletResponse();filter.doFilter(new MockHttpServletRequest("GET","/api/projects/two/export"),accepted,(request,response)->response.setContentType("accepted"));assertEquals("accepted",accepted.getContentType());
    }
    private MockHttpServletRequest upload(){var request=new MockHttpServletRequest("POST","/api/projects/project/attachments");request.setContentType("multipart/form-data; boundary=fixture");return request;}
    @Test void concurrentUploadIsRejectedBeforeItsBodyIsReadAndSlotIsReused()throws Exception{
        var filter=new UploadAdmissionFilter(1);var rejected=new MockHttpServletResponse();
        filter.doFilter(upload(),new MockHttpServletResponse(),(request,response)->filter.doFilter(upload(),rejected,(nestedRequest,nestedResponse)->fail("已超過容量的請求不可進入 multipart 解析")));
        assertEquals(429,rejected.getStatus());assertNotNull(rejected.getHeader("Retry-After"));
        var accepted=new MockHttpServletResponse();filter.doFilter(upload(),accepted,(request,response)->response.setContentType("accepted"));assertEquals("accepted",accepted.getContentType());
    }
    @Test void failedUploadReleasesSlotAndDoesNotBlockLiveness()throws Exception{
        var filter=new UploadAdmissionFilter(1);
        assertThrows(IOException.class,()->filter.doFilter(upload(),new MockHttpServletResponse(),(request,response)->{throw new IOException("fixture");}));
        var response=new MockHttpServletResponse();filter.doFilter(upload(),response,(request,result)->{var live=new MockHttpServletResponse();filter.doFilter(new MockHttpServletRequest("GET","/api/health/live"),live,(r,s)->s.setContentType("live"));assertEquals("live",live.getContentType());result.setContentType("accepted");});assertEquals("accepted",response.getContentType());
    }
    @Test void jsonBackupSharesUploadAdmissionBeforeReadingBody()throws Exception{
        var filter=new UploadAdmissionFilter(1);var backup=new MockHttpServletRequest("POST","/api/import-backup");backup.setContentType("application/json");var rejected=new MockHttpServletResponse();
        filter.doFilter(upload(),new MockHttpServletResponse(),(request,response)->filter.doFilter(backup,rejected,(nestedRequest,nestedResponse)->fail("備份 JSON 必須共用入場名額")));
        assertEquals(429,rejected.getStatus());
        var accepted=new MockHttpServletResponse();filter.doFilter(backup,accepted,(request,response)->response.setContentType("accepted"));assertEquals("accepted",accepted.getContentType());
    }
}
