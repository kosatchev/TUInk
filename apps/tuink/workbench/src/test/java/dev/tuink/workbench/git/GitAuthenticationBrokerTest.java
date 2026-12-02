package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryNetwork.Prompt;
import java.io.IOException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class GitAuthenticationBrokerTest {
    private static FutureTask<char[]> answer(GitAuthenticationBroker broker, long id) {
        var result = new FutureTask<>(() -> broker.answer(new Prompt(id, "Git", "Password", false)));
        var worker = new Thread(result, "headless-authentication"); worker.setDaemon(true); worker.start(); return result;
    }
    @Test void responsesAddressOneChallengeAndVerificationGetsAnIndependentCopy() throws Exception {
        var wakeup = new Semaphore(0);
        try (var broker = new GitAuthenticationBroker(wakeup::release)) {
            var response = answer(broker, 1); assertTrue(wakeup.tryAcquire(3, TimeUnit.SECONDS));
            var wrong = "discard".toCharArray(); broker.reply(2, wrong);
            assertArrayEquals(new char[wrong.length], wrong); assertFalse(broker.pending().answered());
            broker.reply(1, "secret".toCharArray());
            var accepted = response.get(3, TimeUnit.SECONDS); accepted[0] = 'X';
            assertArrayEquals("secret".toCharArray(), broker.nonInteractive().answer(new Prompt(9, "Git", "Password", false)));
            broker.clear();
            assertThrows(IOException.class, () -> broker.nonInteractive().answer(new Prompt(9, "Git", "Password", false)));
        }
    }
    @Test void releasingAnOldPromptCannotDismissTheNewOneAndCancellationUnblocksItsWorker() throws Exception {
        var wakeup = new Semaphore(0);
        try (var broker = new GitAuthenticationBroker(wakeup::release)) {
            var first = answer(broker, 1); assertTrue(wakeup.tryAcquire(3, TimeUnit.SECONDS));
            broker.cancel(); assertNull(first.get(3, TimeUnit.SECONDS)); wakeup.drainPermits();
            var second = answer(broker, 2); assertTrue(wakeup.tryAcquire(3, TimeUnit.SECONDS));
            broker.released(1); assertEquals(2, broker.pending().prompt().id());
            broker.cancel(); assertNull(second.get(3, TimeUnit.SECONDS)); assertNull(broker.pending());
        }
    }
}
