package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.NoticeStatus;

/** Observable result of one dispatch attempt; never claims a booking. */
public record NoticeDispatchResult(String noticeId, NoticeStatus status, String reason, boolean sent) {

    public static NoticeDispatchResult sent(String noticeId) {
        return new NoticeDispatchResult(noticeId, NoticeStatus.SENT, "SENT", true);
    }

    public static NoticeDispatchResult waiting(String noticeId, NoticeStatus status, String reason) {
        return new NoticeDispatchResult(noticeId, status, reason, false);
    }
}
