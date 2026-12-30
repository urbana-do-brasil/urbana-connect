package br.com.urbana.connect.application.scheduling;

import java.util.List;

/**
 * Read-only scheduling state for one contact and conversation. The
 * conversation query never creates, selects or changes a unit handoff.
 */
public interface SchedulingHandoffLookup {
    List<SchedulingHandoffService.SchedulingHandoffView> handoffsFor(String contactId,
                                                                     String conversationId);
}
