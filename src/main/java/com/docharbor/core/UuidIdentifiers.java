package com.docharbor.core;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 只接受完整 UUID 文字；協定識別碼可正規化，實體識別碼仍要求標準小寫。
 */
public final class UuidIdentifiers {
    private static final Pattern UUID_TEXT=Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");
    private UuidIdentifiers() {}
    public static boolean isUuid(String value){return value!=null&&UUID_TEXT.matcher(value).matches();}
    public static boolean isCanonical(String value){return isUuid(value)&&value.equals(value.toLowerCase(Locale.ROOT));}
    public static String canonical(String value){if(!isUuid(value))throw new IllegalArgumentException("UUID 識別碼格式無效。");return value.toLowerCase(Locale.ROOT);}
}
