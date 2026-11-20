package br.com.urbana.connect.application.briefing;

/** Internal notification boundary for a newly submitted briefing. */
public interface BriefingReviewNotifier {
    void notifySubmitted(BriefingReviewNotice notice);
}
