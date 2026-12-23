package com.docharbor.controller;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import com.docharbor.content.ContentException;
import com.docharbor.storage.StorageException;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.SQLException;
import java.util.Locale;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.http.converter.HttpMessageNotReadableException;

@RestControllerAdvice
public class ApiErrors {
    private ResponseEntity<ObjectNode> error(int status,String code,String message){return ResponseEntity.status(status).body(Json.object().set("error",Json.object().put("code",code).put("message",message)));}
    @ExceptionHandler(ApiException.class) ResponseEntity<ObjectNode> api(ApiException e){return error(e.status(),e.code(),e.getMessage());}
    @ExceptionHandler(ContentException.class) ResponseEntity<ObjectNode> content(ContentException e){return error(e.status(),e.code(),e.getMessage());}
    @ExceptionHandler(StorageException.class) ResponseEntity<ObjectNode> storage(StorageException e){return error(e.status(),e.code(),e.getMessage());}
    @ExceptionHandler(DataIntegrityViolationException.class) ResponseEntity<ObjectNode> integrity(DataIntegrityViolationException failure){if(invalidUuid(failure))return api(ApiException.missing());return error(409,"CONSTRAINT_CONFLICT","資料關聯或唯一值已變更，請重新載入。");}
    @ExceptionHandler(DataAccessException.class) ResponseEntity<ObjectNode> database(DataAccessException failure){if(invalidUuid(failure))return api(ApiException.missing());return ResponseEntity.status(503).header("Retry-After","1").body(Json.object().set("error",Json.object().put("code","DATABASE_UNAVAILABLE").put("message","資料庫忙碌或暫時無法使用，請以相同請求識別碼重試。")));}
    private boolean invalidUuid(Throwable failure){
        for(Throwable cause=failure;cause!=null;cause=cause.getCause())if(cause instanceof SQLException sql&&"22P02".equals(sql.getSQLState())&&sql.getMessage()!=null&&sql.getMessage().toLowerCase(Locale.ROOT).contains("invalid input syntax for type uuid"))return true;
        return false;
    }
    @ExceptionHandler(MaxUploadSizeExceededException.class) ResponseEntity<ObjectNode> size(){return error(413,"UPLOAD_TOO_LARGE","檔案超過設定大小。");}
    @ExceptionHandler({IllegalArgumentException.class,HttpMessageNotReadableException.class}) ResponseEntity<ObjectNode> invalid(){return error(422,"INVALID_INPUT","資料格式不正確。");}
}
