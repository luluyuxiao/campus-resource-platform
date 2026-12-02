package com.john.campus.entity;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class LimitedClaimActivity {
    private long id;
    private String title;
    private String description;
    private int total;
    private int reserved;
    private int claimed;
    private long startsAt;
    private long endsAt;
    private String epoch;
    private boolean gateDrained;
    private long createdBy;
}
