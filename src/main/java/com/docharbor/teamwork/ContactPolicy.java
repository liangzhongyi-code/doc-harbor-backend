package com.docharbor.teamwork;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Objects;

public final class ContactPolicy {
    private ContactPolicy() {}
    public record Schedule(String id,String kind,String projectId,String scope,String personId,String delegatePersonId,Instant startAt,Instant endAt,String status) {}
    public record Contact(String id,String sourceKind,String projectId,String scope,String personId,String contactPersonId,String dutyId,String delegationId,boolean needsReassignment) {}
    public static List<Contact> current(List<Schedule> schedules,Set<String> activePeople,Instant now){
        List<Schedule> effective=schedules.stream().filter(row->!now.isBefore(row.startAt())&&now.isBefore(row.endAt())).filter(row->row.kind().equals("duty")||row.status().equals("accepted")).toList();
        List<Contact> contacts=new ArrayList<>();
        for(Schedule source:effective){
            String person=source.personId(),firstDelegation=null;Set<String> visited=new HashSet<>();boolean invalid=false;
            while(true){
                if(!activePeople.contains(person)||!visited.add(person)||visited.size()>32){invalid=true;break;}
                String current=person;
                List<Schedule> matches=effective.stream().filter(row->row.kind().equals("delegation")&&row.personId().equals(current)&&Objects.equals(row.projectId(),source.projectId())&&row.scope().equals(source.scope())).toList();
                if(matches.isEmpty())break;
                if(matches.size()!=1){invalid=true;break;}
                Schedule next=matches.getFirst();if(firstDelegation==null)firstDelegation=next.id();person=next.delegatePersonId();
                if(person==null){invalid=true;break;}
            }
            contacts.add(new Contact(source.id(),source.kind(),source.projectId(),source.scope(),source.personId(),invalid?null:person,source.kind().equals("duty")?source.id():null,firstDelegation,invalid));
        }
        return List.copyOf(contacts);
    }
}
