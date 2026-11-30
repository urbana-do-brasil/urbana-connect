package br.com.urbana.connect.application.notice;

import br.com.urbana.connect.domain.notice.model.OperationalNotice;

import java.util.Optional;

/**
 * Read-only safety gate evaluated before any locator decryption or provider
 * call. A returned reason either suppresses the notice until a later retry or
 * cancels it when the underlying unit is gone or the revision is stale.
 */
public interface NoticeEligibilityGate {
    Optional<String> suppressionReason(OperationalNotice notice);
}
