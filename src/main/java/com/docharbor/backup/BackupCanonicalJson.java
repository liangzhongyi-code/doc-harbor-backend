package com.docharbor.backup;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.json.JsonWriteFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.math.BigDecimal;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;

/**
 * 相容舊版 JSON.stringify 已輸出的備份數值與字串；不修改共用冪等雜湊規則。
 */
public final class BackupCanonicalJson {
    private static final JsonMapper JAVASCRIPT=JsonMapper.builder().disable(JsonWriteFeature.WRITE_HEX_UPPER_CASE).build();
    private static final JsonMapper JAVA_JSON=JsonMapper.builder().build();
    private static final ObjectWriter STRINGS=JAVASCRIPT.writer();
    private static final BigDecimal PLAIN_MIN=new BigDecimal("0.000001");
    private static final BigDecimal PLAIN_MAX=new BigDecimal("1e21");
    private BackupCanonicalJson() {}

    public static String canonical(JsonNode value){StringBuilder result=new StringBuilder();append(value,result);return result.toString();}

    public static String sha256(JsonNode value){return digest(value,true);}

    public static String legacyJavaSha256(JsonNode value){return digest(value,false);}

    private static String digest(JsonNode value,boolean javascript){
        try{
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(var output=new DigestOutputStream(OutputStream.nullOutputStream(),digest);
                var writer=new OutputStreamWriter(output,StandardCharsets.UTF_8);
                JsonGenerator generator=(javascript?JAVASCRIPT:JAVA_JSON).getFactory().createGenerator(writer)){
                write(value,generator,javascript);
            }
            return HexFormat.of().formatHex(digest.digest());
        }catch(IOException|NoSuchAlgorithmException failure){throw new IllegalArgumentException("備份無法計算校驗。",failure);}
    }

    private static void write(JsonNode node,JsonGenerator generator,boolean javascript)throws IOException{
        if(node==null||node.isNull()){generator.writeNull();return;}
        if(node.isObject()){
            var keys=new ArrayList<String>();node.fieldNames().forEachRemaining(keys::add);keys.sort(String::compareTo);
            generator.writeStartObject();
            for(String key:keys){generator.writeFieldName(key);write(node.get(key),generator,javascript);}
            generator.writeEndObject();return;
        }
        if(node.isArray()){generator.writeStartArray();for(JsonNode item:node)write(item,generator,javascript);generator.writeEndArray();return;}
        if(!javascript){generator.writeTree(node);return;}
        if(node.isTextual()){generator.writeString(node.textValue());return;}
        if(node.isBoolean()){generator.writeBoolean(node.booleanValue());return;}
        if(node.isNumber()){generator.writeNumber(number(node.decimalValue()));return;}
        throw new IllegalArgumentException("備份包含不支援的 JSON 值。");
    }

    private static void append(JsonNode node,StringBuilder result){
        if(node==null||node.isNull()){result.append("null");return;}
        if(node.isObject()){
            var keys=new ArrayList<String>();node.fieldNames().forEachRemaining(keys::add);keys.sort(String::compareTo);
            result.append('{');boolean first=true;
            for(String key:keys){if(!first)result.append(',');first=false;result.append(quote(key)).append(':');append(node.get(key),result);}
            result.append('}');return;
        }
        if(node.isArray()){
            result.append('[');boolean first=true;
            for(JsonNode item:node){if(!first)result.append(',');first=false;append(item,result);}
            result.append(']');return;
        }
        if(node.isTextual()){result.append(quote(node.textValue()));return;}
        if(node.isBoolean()){result.append(node.booleanValue());return;}
        if(node.isNumber()){result.append(number(node.decimalValue()));return;}
        throw new IllegalArgumentException("備份包含不支援的 JSON 值。");
    }

    private static String quote(String value){
        try{return STRINGS.writeValueAsString(value);}
        catch(JsonProcessingException failure){throw new IllegalArgumentException("備份字串無法序列化。",failure);}
    }

    private static String number(BigDecimal value){
        if(value.signum()==0)return "0";
        BigDecimal normalized=value.stripTrailingZeros(),absolute=normalized.abs();
        if(absolute.compareTo(PLAIN_MIN)>=0&&absolute.compareTo(PLAIN_MAX)<0)return normalized.toPlainString();
        String digits=normalized.unscaledValue().abs().toString();long exponent=(long)normalized.precision()-normalized.scale()-1;
        String mantissa=digits.length()==1?digits:digits.charAt(0)+"."+digits.substring(1);
        return (normalized.signum()<0?"-":"")+mantissa+"e"+(exponent>=0?"+":"")+exponent;
    }
}
