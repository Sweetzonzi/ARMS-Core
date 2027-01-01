package io.github.sweetzonzi.arms_core.common.debug;

import cn.solarmoon.spark_core.state_machine.graph.StateNode;
import cn.solarmoon.spark_core.state_machine.graph.StateGraphController;
import cn.solarmoon.spark_core.state_machine.presets.StateVariableKeys;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.MechaConditionSnapshot;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.state.MechaStateVariableKeys;
import io.github.sweetzonzi.machine_max.util.QueuedCsvWriter;
import net.neoforged.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 记录权威逻辑图与服务端表现图的实际状态转移。 */
public final class MechaStateTrace {

    public static final String HEADER = "wall_ms,tick,physics_tick,dimension,assembly,machine,from,to,event,"
            + "locomotion_mode,gait,posture,vertical,available_modes,move_x,move_z,has_input,try_sprint,"
            + "try_walk,try_crouch,jump_pressed,on_ground,is_airborne,is_drifting";

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");
    private static final ThreadLocal<StepContext> CURRENT_STEP = new ThreadLocal<>();
    private static volatile @Nullable Session serverSession;

    private MechaStateTrace() {
    }

    public static synchronized String startServer() {
        Session current = serverSession;
        if (current != null) return current.describe();
        Path directory = FMLPaths.GAMEDIR.get().resolve("logs/arms_core");
        try {
            QueuedCsvWriter writer = QueuedCsvWriter.open(directory,
                    "state-" + FILE_STAMP.format(LocalDateTime.now()), HEADER, 65536);
            Session session = new Session(writer);
            serverSession = session;
            return session.describe();
        } catch (IOException error) {
            ARMS.LOGGER.error("无法创建状态转移记录文件", error);
            throw new IllegalStateException("无法创建状态转移记录文件，详见日志");
        }
    }

    public static synchronized @Nullable String stopServer() {
        Session session = serverSession;
        if (session == null) return null;
        serverSession = null;
        session.close();
        return session.describe();
    }

    public static boolean isServerRecording() {
        return serverSession != null;
    }

    /** 物理步边界固定游戏刻和本机物理步序号，图回调只在此作用域内写记录。 */
    public static void beginPhysicsStep(ArmsCore core, long physicsTick) {
        Session session = serverSession;
        if (!core.isAuthoritative() || session == null) {
            CURRENT_STEP.remove();
            return;
        }
        CURRENT_STEP.set(new StepContext(session, core, core.getLevel().getGameTime(), physicsTick));
    }

    public static void endPhysicsStep() {
        CURRENT_STEP.remove();
    }

    /** 状态机在完成目标节点 entry 后调用，避免把尚未生效的目标动作写成当前状态。 */
    public static void recordTransition(String machine, String from, String to, @Nullable String event) {
        StepContext step = CURRENT_STEP.get();
        if (step == null || serverSession != step.session) return;

        MechaControl control = step.core.getMechaControl();
        if (control == null) return;
        synchronized (step.session) {
            step.session.observedMachines.computeIfAbsent(step.core.getAssemblyId(), ignored -> new HashSet<>())
                    .add(machine);
            writeRow(step, machine, from, to, event == null ? "auto" : event, control);
        }
    }

    /**
     * 服务端物理线程记录输入、动作与逻辑值的变化，足音动作附带落脚序号。
     * @param core 当前调试会话的机体
     * @param control 发布本步状态的控制器
     */
    public static void recordSnapshotChanges(ArmsCore core, MechaControl control) {
        StepContext step = CURRENT_STEP.get();
        if (step == null || step.core != core || serverSession != step.session) return;

        MechaControl.LogicStateSnapshot state = control.snapshotLogicState();
        MechaConditionSnapshot input = control.getConditionSnapshot();
        StateSnapshot nextState = new StateSnapshot(state.locomotionMode().name(), state.gait().name(),
                state.posture().name(), state.vertical().name(), state.availableModes(), state.airConfirmed());
        InputSnapshot nextInput = new InputSnapshot(input.moveWorld().x(), input.moveWorld().z(),
                input.trySprint(), input.tryWalk(), input.tryCrouch(), input.jumpPressed());
        synchronized (step.session) {
            if (step.session.graphBaselines.add(core.getAssemblyId())) {
                Set<String> observed = step.session.observedMachines.computeIfAbsent(
                        core.getAssemblyId(), ignored -> new HashSet<>());
                for (Map.Entry<String, String> entry : control.snapshotMachineStates().entrySet()) {
                    if (observed.add(entry.getKey())) {
                        writeRow(step, entry.getKey(), "<unobserved>", entry.getValue(), "initial", control);
                    }
                }
            }
            StateSnapshot previousState = step.session.states.put(core.getAssemblyId(), nextState);
            if (!nextState.equals(previousState)) {
                writeRow(step, "logic.values", previousState == null ? "<unobserved>" : previousState.format(),
                        nextState.format(), previousState == null ? "initial" : "changed", control);
            }
            for (var event : control.motionEvents()) {
                writeRow(step, "motion", "", event.kind().name(),
                        event.foot() < 0 ? "applied" : "foot=" + event.foot(), control);
            }
            InputSnapshot previousInput = step.session.inputs.put(core.getAssemblyId(), nextInput);
            if (!nextInput.equals(previousInput)) {
                writeRow(step, "input", previousInput == null ? "<unobserved>" : previousInput.format(),
                        nextInput.format(), previousInput == null ? "initial" : "changed", control);
            }
        }
    }

    private static void writeRow(StepContext step, String machine, String from, String to, String event,
                                 MechaControl control) {
        MechaControl.LogicStateSnapshot state = control.snapshotLogicState();
        MechaConditionSnapshot input = control.getConditionSnapshot();
        var variables = control.getVariables();
        var move = input.moveWorld();
        step.session.writer.offer(QueuedCsvWriter.row(
                System.currentTimeMillis(), step.tick, step.physicsTick,
                step.core.getLevel().dimension().location(), step.core.getAssemblyId(), machine, from, to, event,
                state.locomotionMode(), state.gait(), state.posture(), state.vertical(), state.availableModes(),
                move.x(), move.z(), variables.get(MechaStateVariableKeys.HAS_INPUT),
                input.trySprint(), input.tryWalk(), input.tryCrouch(), input.jumpPressed(),
                variables.get(StateVariableKeys.ON_GROUND),
                variables.get(MechaStateVariableKeys.IS_AIRBORNE),
                variables.get(MechaStateVariableKeys.IS_DRIFTING)));
    }

    public static synchronized void flush() {
        Session session = serverSession;
        if (session != null) session.flush();
    }

    public static synchronized void stopAll() {
        Session session = serverSession;
        serverSession = null;
        if (session != null) session.close();
        CURRENT_STEP.remove();
    }

    /** Hooks capture a transition at entry, and record graph activation/deactivation as state changes too. */
    public static final class TransitionHook {
        private final String machine;
        private @Nullable String pendingFrom;
        private @Nullable String pendingEvent;

        public TransitionHook(String machine) {
            this.machine = machine;
        }

        public void onTriggered(StateGraphController.ActionEvent event, @Nullable StateNode source,
                                @Nullable StateNode target) {
            pendingFrom = source == null ? "<unknown>" : source.getName();
            pendingEvent = event == null || event.getType() == null ? null : event.getType();
        }

        public void onEntry(StateNode node) {
            String from = pendingFrom;
            recordTransition(machine, from == null ? "<inactive>" : from, node.getName(),
                    from == null ? "start" : pendingEvent);
            pendingFrom = null;
            pendingEvent = null;
        }

        public void onExit(StateNode node) {
            if (pendingFrom == null) {
                recordTransition(machine, node.getName(), "<inactive>", "deactivate");
            }
        }
    }

    private static final class StepContext {
        private final Session session;
        private final ArmsCore core;
        private final long tick;
        private final long physicsTick;

        private StepContext(Session session, ArmsCore core, long tick, long physicsTick) {
            this.session = session;
            this.core = core;
            this.tick = tick;
            this.physicsTick = physicsTick;
        }
    }

    private static final class Session {
        private final QueuedCsvWriter writer;
        private final Map<UUID, StateSnapshot> states = new HashMap<>();
        private final Map<UUID, InputSnapshot> inputs = new HashMap<>();
        private final Map<UUID, Set<String>> observedMachines = new HashMap<>();
        private final Set<UUID> graphBaselines = new HashSet<>();
        private boolean overflowReported;

        private Session(QueuedCsvWriter writer) {
            this.writer = writer;
        }

        private String describe() {
            return writer.path() + "（" + writer.samples() + " 行，丢弃 " + writer.dropped() + " 行）";
        }

        private void flush() {
            try {
                writer.flush();
            } catch (IOException failure) {
                ARMS.LOGGER.error("状态转移记录写盘失败", failure);
                if (serverSession == this) serverSession = null;
                close();
            }
            if (!overflowReported && writer.dropped() > 0) {
                overflowReported = true;
                ARMS.LOGGER.warn("状态转移记录队列溢出，文件不完整：{}", describe());
            }
        }

        private void close() {
            try {
                writer.close();
            } catch (IOException failure) {
                ARMS.LOGGER.error("状态转移记录关闭失败 {}", writer.path(), failure);
            }
        }
    }

    private record StateSnapshot(String mode, String gait, String posture, String vertical, int availableModes,
                                 boolean airConfirmed) {
        private String format() {
            return "mode=" + mode + "|gait=" + gait + "|posture=" + posture + "|vertical=" + vertical
                    + "|available=" + availableModes + "|air_confirmed=" + airConfirmed;
        }
    }

    private record InputSnapshot(float moveX, float moveZ, boolean sprint, boolean walk,
                                 boolean crouch, boolean jump) {
        private String format() {
            return String.format(Locale.ROOT,
                    "move=(%.3f,%.3f)|sprint=%s|walk=%s|crouch=%s|jump=%s",
                    moveX, moveZ, sprint, walk, crouch, jump);
        }
    }
}
