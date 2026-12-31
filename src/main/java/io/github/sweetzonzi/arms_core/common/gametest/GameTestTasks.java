package io.github.sweetzonzi.arms_core.common.gametest;

import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestInfo;
import net.minecraft.gametest.framework.GameTestListener;
import net.minecraft.gametest.framework.GameTestRunner;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

/** 服务端主线程与物理任务之间的 GameTest 结果和资源交接。 */
final class GameTestTasks {
    private GameTestTasks() {}

    /** 主线程在 thenExecute 中读取已完成的任务。序列只捕获 GameTest 断言，保留物理线程的异常链。 */
    static <T> T result(CompletableFuture<T> task) {
        try {
            return task.join();
        } catch (CompletionException | CancellationException error) {
            Throwable cause = error.getCause() == null ? error : error.getCause();
            var failure = new GameTestAssertException(cause.toString());
            failure.initCause(cause);
            throw failure;
        }
    }

    /** 主线程为本次试验注册清理动作，覆盖成功、断言失败和超时。重试由各自的试验重新登记。 */
    static void onFinish(GameTestHelper helper, Runnable cleanup) {
        helper.testInfo.addListener(new GameTestListener() {
            @Override public void testStructureLoaded(GameTestInfo info) {}
            @Override public void testPassed(GameTestInfo info, GameTestRunner runner) { cleanup.run(); }
            @Override public void testFailed(GameTestInfo info, GameTestRunner runner) { cleanup.run(); }
            @Override public void testAddedForRerun(GameTestInfo previous, GameTestInfo next, GameTestRunner runner) {}
        });
    }
}
