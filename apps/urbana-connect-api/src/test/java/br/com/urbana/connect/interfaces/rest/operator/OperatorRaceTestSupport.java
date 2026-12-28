package br.com.urbana.connect.interfaces.rest.operator;

import br.com.urbana.connect.application.operator.OperatorConversationMessagingService;
import org.bson.Document;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.UpdateDefinition;

import java.lang.management.ManagementFactory;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;

import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doAnswer;

final class OperatorRaceTestSupport {

    private OperatorRaceTestSupport() {
    }

    static CountDownLatch observeBusyLease(MongoTemplate mongo, String conversationId) {
        CountDownLatch contended = new CountDownLatch(1);
        doAnswer(invocation -> {
            Document result = (Document) invocation.callRealMethod();
            if (result == null) {
                contended.countDown();
            }
            return result;
        }).when(mongo).findAndModify(
                argThat((Query query) -> conversationId.equals(query.getQueryObject().getString("_id"))),
                any(UpdateDefinition.class), any(FindAndModifyOptions.class), eq(Document.class),
                eq("operator_conversation_locks"));
        return contended;
    }

    static void awaitWaitingSend(long ownerThreadId) {
        var threads = ManagementFactory.getThreadMXBean();
        await().alias("second send queued behind first sender").atMost(Duration.ofSeconds(5))
                .until(() -> Arrays.stream(threads.dumpAllThreads(false, false)).anyMatch(thread ->
                        thread.getLockOwnerId() == ownerThreadId
                                && thread.getThreadState() == Thread.State.WAITING
                                && Arrays.stream(thread.getStackTrace()).anyMatch(frame ->
                                frame.getClassName().equals(OperatorConversationMessagingService.class.getName())
                                        && frame.getMethodName().equals("acquire"))));
    }
}
