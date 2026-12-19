package com.chaflow.server.model;

import com.chaflow.server.enums.CallStatus;
import com.chaflow.server.enums.CallType;
import java.time.Instant;

public record Call(long id, long callerId, long receiverId, CallType type,
                   CallStatus status, Instant createdAt, Instant answeredAt, Instant endedAt) {


}
