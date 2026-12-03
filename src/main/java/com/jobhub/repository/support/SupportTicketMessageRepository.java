package com.jobhub.repository.support;

import com.jobhub.entity.support.SupportTicketMessage;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SupportTicketMessageRepository extends JpaRepository<SupportTicketMessage, Long> {
    List<SupportTicketMessage> findAllByTicketIdOrderByMessageIdAsc(Long ticketId);

    long countByTicketId(Long ticketId);
}
