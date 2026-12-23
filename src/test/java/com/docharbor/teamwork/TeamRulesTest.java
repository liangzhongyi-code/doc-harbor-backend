package com.docharbor.teamwork;

import com.docharbor.core.ApiException;
import com.docharbor.core.Json;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TeamRulesTest {

    @Test void T08_endExclusiveAllowsAdjacentDuty() {
        Instant a=Instant.parse("2026-12-01T00:00:00Z"),b=a.plusSeconds(3600),c=b.plusSeconds(3600);
        assertFalse(TeamRules.overlaps(a,b,b,c));
        assertTrue(TeamRules.overlaps(a,c,b,c));
    }
    @Test void T08_rejectsSelfAndInvalidInterval() {
        Instant now=Instant.now();
        assertThrows(ApiException.class,()->TeamRules.interval("p1","p1",now,now.plusSeconds(1)));
        assertThrows(ApiException.class,()->TeamRules.interval("p1","p2",now,now));
        assertDoesNotThrow(()->TeamRules.interval("p1","p2",now,now.plusSeconds(1)));
    }
}
