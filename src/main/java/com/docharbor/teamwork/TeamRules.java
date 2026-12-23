package com.docharbor.teamwork;

import com.docharbor.core.ApiException;
import java.time.Instant;

public final class TeamRules {
    private TeamRules() {}
    public static boolean overlaps(Instant start, Instant end, Instant otherStart, Instant otherEnd) { return start.isBefore(otherEnd) && otherStart.isBefore(end); }
    public static void interval(String person, String delegate, Instant start, Instant end) {
        if (person == null || person.isBlank() || person.equals(delegate) || !start.isBefore(end)) throw ApiException.invalid("人員或代理期間無效。");
    }
}
