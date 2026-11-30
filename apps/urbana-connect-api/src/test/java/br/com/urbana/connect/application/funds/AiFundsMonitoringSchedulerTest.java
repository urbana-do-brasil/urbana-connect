package br.com.urbana.connect.application.funds;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AiFundsMonitoringSchedulerTest {

    private final AiFundsMonitorService monitor = mock(AiFundsMonitorService.class);
    private final AiFundsMonitoringScheduler scheduler = new AiFundsMonitoringScheduler(monitor);

    @Test
    void pollsTheMonitor() {
        scheduler.poll();

        verify(monitor).pollOnce();
    }

    @Test
    void aProviderFailureNeverEscapesTheScheduledPoll() {
        doThrow(new IllegalStateException("provider offline")).when(monitor).pollOnce();

        assertThatCode(scheduler::poll).doesNotThrowAnyException();
    }
}
