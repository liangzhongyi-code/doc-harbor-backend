package com.docharbor.teamwork;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ContactPolicyTest {
    private final Instant start=Instant.parse("2027-01-01T00:00:00Z"),end=start.plusSeconds(3600);
    private ContactPolicy.Schedule duty(){return new ContactPolicy.Schedule("d","duty","p","api","a",null,start,end,"open");}
    private ContactPolicy.Schedule delegation(String id,String project,String scope,String from,String to,String status){return new ContactPolicy.Schedule(id,"delegation",project,scope,from,to,start,end,status);}
    @Test void T07_startIncludedEndExcludedAndPendingDoesNotChangeContact(){
        var schedules=List.of(duty(),delegation("x","p","api","a","b","pending"));
        assertTrue(ContactPolicy.current(schedules,Set.of("a","b"),start.minusNanos(1)).isEmpty());
        var contacts=ContactPolicy.current(schedules,Set.of("a","b"),start);assertEquals(1,contacts.size());assertEquals("a",contacts.getFirst().contactPersonId());
        assertTrue(ContactPolicy.current(schedules,Set.of("a","b"),end).isEmpty());
    }
    @Test void T07_acceptedDelegationIsScopedAndLeavesOriginalPersonIntact(){
        var wrong=delegation("wrong","other","api","a","c","accepted");var right=delegation("x","p","api","a","b","accepted");
        var contact=ContactPolicy.current(List.of(duty(),wrong,right),Set.of("a","b","c"),start).stream().filter(row->row.sourceKind().equals("duty")).findFirst().orElseThrow();
        assertEquals("a",contact.personId());assertEquals("b",contact.contactPersonId());assertEquals("x",contact.delegationId());assertFalse(contact.needsReassignment());
        assertEquals("a",ContactPolicy.current(List.of(duty(),delegation("x","p","other","a","b","accepted")),Set.of("a","b"),start).getFirst().contactPersonId());
    }
    @Test void T07_chainAndDisabledPersonNeverInventReplacement(){
        var first=delegation("x","p","api","a","b","accepted");var second=delegation("y","p","api","b","c","accepted");
        assertEquals("c",ContactPolicy.current(List.of(duty(),first,second),Set.of("a","b","c"),start).getFirst().contactPersonId());
        var disabled=ContactPolicy.current(List.of(duty(),first,second),Set.of("a","c"),start).getFirst();assertTrue(disabled.needsReassignment());assertNull(disabled.contactPersonId());
    }
    @Test void T07_expiredDelegationRestoresDutyContactAndStandaloneDelegationAppears(){
        var shortLeave=new ContactPolicy.Schedule("x","delegation","p","api","a","b",start,start.plusSeconds(60),"accepted");
        assertEquals("a",ContactPolicy.current(List.of(duty(),shortLeave),Set.of("a","b"),start.plusSeconds(60)).getFirst().contactPersonId());
        var only=ContactPolicy.current(List.of(shortLeave),Set.of("a","b"),start).getFirst();assertEquals("delegation",only.sourceKind());assertNull(only.dutyId());assertEquals("b",only.contactPersonId());
    }
}
