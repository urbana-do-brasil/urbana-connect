package br.com.urbana.connect.domain.reception.port.out;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;

import java.util.Optional;

public interface HumanAttendanceGateway {
    Optional<HumanAttendance> findByConversationId(String conversationId);

    HumanAttendance save(HumanAttendance attendance);

    void deleteByConversationId(String conversationId);
}
