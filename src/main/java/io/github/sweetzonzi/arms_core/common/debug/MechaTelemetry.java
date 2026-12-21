package io.github.sweetzonzi.arms_core.common.debug;

import com.jme3.bullet.objects.PhysicsRigidBody;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.IArmsHost;
import io.github.sweetzonzi.arms_core.common.control.MechaCharacter;
import io.github.sweetzonzi.arms_core.common.control.MechaControl;
import io.github.sweetzonzi.arms_core.common.control.MechaRootConstraint;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.util.QueuedCsvWriter;
import net.minecraft.core.Rotations;
import net.neoforged.fml.loading.FMLPaths;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 双端 × 双线程的位姿录制：把控制器、锚点与核心 subPart 的位姿 / 速度按时间写成 CSV。
 *
 * <p><b>为什么分两条通道。</b>同一份数据在物理线程与主线程上不是同一件事：物理线程手里的刚体
 * 位姿是求解器当前的真实状态；主线程手里的 {@code DATA_POS} / {@code DATA_VEL} 是准备发给客户端
 * 的那一份，{@code SubPart.transform} / {@code oldTransform} 则是渲染插值的两端。抖动出现在
 * 哪一段，要靠两条通道对齐时间戳才能判断，所以每次录制开两个文件：</p>
 *
 * <pre>
 *   logs/arms_core/server-physics-&lt;时间戳&gt;.csv   物理线程：控制器刚体、锚点刚体、核心 subPart 刚体
 *   logs/arms_core/server-main-&lt;时间戳&gt;.csv      主线程：DATA_POS / DATA_VEL / DATA_YAW、宿主实体位置
 *   logs/arms_core/client-physics-&lt;时间戳&gt;.csv   物理线程：客户端 subPart 刚体（运动学，位姿来自同步）
 *   logs/arms_core/client-main-&lt;时间戳&gt;.csv      主线程：同步值、subPart 的 transform / oldTransform
 * </pre>
 *
 * <p><b>锚点只在物理线程。</b>{@code MechaRootConstraint#anchor} 是约束 A 端的运动学刚体，没有客户端副本，
 * 也不参与任何插值；它只出现在 {@code server-physics} 里。客户端那条呈现时间轴在录制的
 * {@code pres_ctrl} 行（控制器呈现缓冲的右端，见 {@link #appendPresentation}），与它无关。</p>
 *
 * <p><b>开关。</b>服务端用 {@code /arms debug record start|stop}，客户端用 {@code /armsc debug record start|stop}
 * （客户端命令见 {@code client/ClientTelemetryCommand.java}）。两端各写各的文件；单人游戏下两端在同一个
 * JVM 里，但各走各的静态会话与写线程。</p>
 *
 * <p><b>线程模型。</b>采样点有两个：物理步（物理线程）与主线程 tick（主线程）。物理线程只把已经格式化的行
 * 放进 {@link QueuedCsvWriter} 的无锁队列，主线程每 tick 排空写盘；因此磁盘慢不会拖住物理步进。队列本身是线程安全的，
 * 写入口只有一个。</p>
 *
 * <p>列定义见 {@link #HEADER}。{@code role} 的取值：{@code controller}（控制器刚体）、
 * {@code anchor}（运动学锚点，仅服务端物理通道）、{@code sub}（核心 subPart 刚体）、
 * {@code sync_ctrl}（同步值）、{@code host}（宿主实体位置）、{@code sub_old}（零件渲染插值的起点）、
 * {@code sub_raw}（核心 subPart 自己的同步值，即它的网络真值）、
 * {@code pres_ctrl}（控制器呈现缓冲的右端，供宿主摆位与动画 LOD 使用）。速度列：控制器与核心刚体读刚体本身；
 * 锚点写 {@code MechaRootConstraint} 保存的本步目标速度（运动学刚体的速度读不回来）；客户端 subPart 也是
 * 运动学刚体，写 {@code NaN}。</p>
 *
 * <p><b>{@code sub} 与 {@code pres_ctrl} 的附加列是缓冲计数。</b>两者的 {@code extra2}{@code extra3}{@code extra4}
 * 依次是「累计停住 tick 数 / 累计丢弃样本数 / 当前余量」，来源是
 * {@code ../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/DestroyableObject.java#presentationStarvedTicks}
 * 与 {@code common/ArmsCore.java#presentationStarvedTicks}。三个数回答的是同一个问题：停帧究竟是供给的样本
 * 少于播放的 tick（停住数一直涨、余量始终 0），还是积压后的追赶（丢弃数上涨）。服务端没有呈现缓冲，
 * 这些列在服务端写 {@code 0/0/-1}。</p>
 *
 * <p><b>{@code host} 的附加列是 {@code xo/yo/zo}。</b>它们与主位置列一起给出宿主的插值区间
 * （见 {@link #appendHost}）。</p>
 *
 * @author Sweetzonzi
 */
public final class MechaTelemetry {

    /**
     * CSV 列名。总列数 27：
     * 4 个整数、5 个字符串、13 个浮点、4 个附加字符串和 1 个支撑探针诊断字段。
     */
    public static final String HEADER = "wall_ms,nanos,tick,seq,side,lane,assembly,role,name,"
            + "x,y,z,qx,qy,qz,qw,vx,vy,vz,wx,wy,wz,extra1,extra2,extra3,extra4,support_diag";

    private static final String ROW_FORMAT = "%d,%d,%d,%d,%s,%s,%s,%s,%s,"
            + "%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%.6f,%s,%s,%s,%s,%s";

    private static final DateTimeFormatter FILE_STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /** 服务端会话；{@code null} 表示未在录制。 */
    private static volatile Session serverSession;
    /** 客户端会话；{@code null} 表示未在录制。 */
    private static volatile Session clientSession;

    private MechaTelemetry() {
    }

    // ==========================================
    // 开关
    // ==========================================

    /** 开/停服务端录制，返回本次操作涉及的文件说明。 */
    public static synchronized String startServer() {
        Session existing = serverSession;
        if (existing != null) return existing.describe();
        Session session = open("server");
        if (session == null) throw new IllegalStateException("创建服务端录制文件失败，详见日志");
        serverSession = session;
        return session.describe();
    }

    /** 停止服务端录制；未在录制时返回 {@code null}。 */
    public static synchronized @Nullable String stopServer() {
        Session session = serverSession;
        if (session == null) return null;
        serverSession = null;
        session.close();
        return session.describe();
    }

    /** 开/停客户端录制，返回本次操作涉及的文件说明。 */
    public static synchronized String startClient() {
        Session existing = clientSession;
        if (existing != null) return existing.describe();
        Session session = open("client");
        if (session == null) throw new IllegalStateException("创建客户端录制文件失败，详见日志");
        clientSession = session;
        return session.describe();
    }

    /** 停止客户端录制；未在录制时返回 {@code null}。 */
    public static synchronized @Nullable String stopClient() {
        Session session = clientSession;
        if (session == null) return null;
        clientSession = null;
        session.close();
        return session.describe();
    }

    public static boolean isServerRecording() {
        return serverSession != null;
    }

    public static boolean isClientRecording() {
        return clientSession != null;
    }

    /** 维度卸载时收尾，避免文件句柄跟着旧维度泄漏。 */
    public static synchronized void stopAll() {
        Session server = serverSession;
        serverSession = null;
        if (server != null) server.close();
        Session client = clientSession;
        clientSession = null;
        if (client != null) client.close();
    }

    // ==========================================
    // 采样入口
    // ==========================================

    /**
     * 物理线程：每个物理步一次。服务端记控制器刚体、锚点刚体与核心 subPart 刚体；
     * 客户端只记核心 subPart 刚体（它没有控制器刚体与锚点刚体）。
     *
     * @param core 本步已经写入根约束的装配体
     * @param dt   本物理步的时长 (s)
     * @param warped 步初是否消费了宿主传送
     */
    public static void onPhysicsStep(ArmsCore core, float dt, boolean warped) {
        Session session = core.isAuthoritative() ? serverSession : clientSession;
        if (session == null) return;

        long wall = System.currentTimeMillis();
        long nanos = System.nanoTime();
        long tick = core.getLevel().getGameTime();
        long seq = session.physicsSeq.incrementAndGet();
        String dtText = format(dt);

        if (core.isAuthoritative()) {
            MechaControl control = core.getMechaControl();
            MechaCharacter controller = control == null ? null : control.getBody();
            if (controller != null) {
                appendRigid(session.physics, wall, nanos, tick, seq, session.side, "physics",
                        core.getAssemblyId(), "controller", "body", controller, dtText);
                appendSupport(session.physics, wall, nanos, tick, seq, session.side,
                        core.getAssemblyId(), controller, dt, warped, control);
            }
            var physics = core.getBodyPhysics();
            if (physics != null) {
                appendAnchor(session.physics, wall, nanos, tick, seq, session.side,
                        core.getAssemblyId(), physics.rootConstraint(), dtText);
            }
        }
        appendSubPartBodies(session, core, wall, nanos, tick, seq, dtText);
    }

    /**
     * 服务端主线程：{@code syncToClients} 写完 {@code syncedData} 之后调用。
     * 记的是「即将发给客户端的值」，不是刚体当前值。
     */
    public static void onServerMainTick(ArmsCore core) {
        Session session = serverSession;
        if (session == null || core.getMechaControl() == null) return;

        long wall = System.currentTimeMillis();
        long nanos = System.nanoTime();
        long tick = core.getLevel().getGameTime();
        long seq = session.mainSeq.incrementAndGet();

        appendSyncedController(session, core, wall, nanos, tick, seq);
        appendSubPartRaw(session, core, wall, nanos, tick, seq);
        appendHost(session, core, wall, nanos, tick, seq);
    }

    /**
     * 客户端主线程：每 tick 一次，记同步值与渲染插值用的两帧 {@code Transform}。
     *
     * <p>客户端没有控制器刚体，也没有约束锚点：控制器一侧能拿到的是同步后的 {@code DATA_POS} /
     * {@code DATA_VEL}，插值一侧是 {@code SubPart.transform} / {@code oldTransform}。</p>
     * <p>{@code sub}/{@code sub_old} 提供零件模型与调试框共用的插值样对，见
     * {@code client/MechaPlayerRenderer.java#renderBodyParts}。</p>
     */
    public static void onClientMainTick(ArmsCore core) {
        Session session = clientSession;
        if (session == null) return;

        long wall = System.currentTimeMillis();
        long nanos = System.nanoTime();
        long tick = core.getLevel().getGameTime();
        long seq = session.mainSeq.incrementAndGet();

        appendSyncedController(session, core, wall, nanos, tick, seq);
        appendPresentation(session, core, wall, nanos, tick, seq);
        appendSubPartRaw(session, core, wall, nanos, tick, seq);
        appendPartTransforms(session, core, wall, nanos, tick, seq, "sub", false);
        appendPartTransforms(session, core, wall, nanos, tick, seq, "sub_old", true);
        appendHost(session, core, wall, nanos, tick, seq);
    }

    /** 主线程：把服务端两条通道的队列写盘。 */
    public static void flushServer() {
        Session session = serverSession;
        if (session == null) return;
        session.flush();
    }

    /** 主线程：把客户端两条通道的队列写盘。 */
    public static void flushClient() {
        Session session = clientSession;
        if (session == null) return;
        session.flush();
    }

    // ==========================================
    // 行构造
    // ==========================================

    private static void appendSubPartBodies(Session session, ArmsCore core, long wall, long nanos,
                                            long tick, long seq, String dtText) {
        var corePart = core.getCorePart();
        if (corePart == null) return;
        for (Map.Entry<String, SubPart> entry : corePart.subParts.entrySet()) {
            PhysicsRigidBody body = entry.getValue().body;
            appendRigid(session.physics, wall, nanos, tick, seq, session.side, "physics",
                    core.getAssemblyId(), "sub", entry.getKey(), body, dtText);
        }
    }

    private static void appendRigid(QueuedCsvWriter out, long wall, long nanos, long tick, long seq,
                                    String side, String lane, UUID assembly, String role, String name,
                                    PhysicsRigidBody body, String extra1) {
        Vector3f location = body.getPhysicsLocation(null);
        Quaternion rotation = body.getPhysicsRotation(null);
        boolean dynamic = body.isDynamic();
        Vector3f linear = dynamic ? body.getLinearVelocity(null) : null;
        Vector3f angular = dynamic ? body.getAngularVelocity(null) : null;
        append(out, wall, nanos, tick, seq, side, lane, assembly, role, name,
                location, rotation, linear, angular, extra1, "", "", dynamic ? "dynamic" : "kinematic");
    }

    /**
     * 锚点行：位姿直接读刚体，速度用 {@link MechaRootConstraint} 保存的本步写入值。
     * 运动学刚体的 {@code getLinearVelocity} 在 Minie 里带 {@code assert isDynamic()}，读不回来。
     */
    private static void appendAnchor(QueuedCsvWriter out, long wall, long nanos, long tick, long seq,
                                     String side, UUID assembly, MechaRootConstraint physics, String extra1) {
        PhysicsRigidBody anchor = physics.anchor();
        append(out, wall, nanos, tick, seq, side, "physics", assembly, "anchor", "anchor",
                anchor.getPhysicsLocation(null), anchor.getPhysicsRotation(null),
                physics.anchorLinearVelocity(null), physics.anchorAngularVelocity(null),
                extra1, "", "", "kinematic");
    }

    /**
     * 支撑诊断行（PRE、求解前）：x/y/z 分别是逻辑底部 controllerBottomY、支撑面 groundY、承重指令 minRootHeight；
     * vx 是本步将写入根约束的绝对下限 lastMinRootY，vy 是底部间隙 groundGap，vz 是姿态请求偏移 poseRootOffsetY。
     * extra1 依次为 supported/grounded/minRootHeightValid，extra2 为运动模式，extra3 为物理步长，extra4 依次为 warped/steppedUp。
     * support_diag 记录探针路径、扫掠区间、原始/有效命中数、筛选计数、接地保留判据和最近有效命中。
     */
    private static void appendSupport(QueuedCsvWriter out, long wall, long nanos, long tick, long seq,
                                      String side, UUID assembly, MechaCharacter controller, float dt, boolean warped, MechaControl control) {
        var root = control.getLocomotion().reference();
        float rootY = root == null ? Float.NaN : root.body.getPhysicsLocation(null).y;
        append(out, wall, nanos, tick, seq, side, "physics", assembly, "support", "state",
                new Vector3f(controller.getControllerBottomY(), controller.getGroundY(), controller.getMinRootHeight()),
                null,
                new Vector3f(controller.getLastMinRootY(), controller.getGroundGap(), controller.getPoseRootOffsetY()),
                null,
                controller.isSupported() + "/" + controller.isOnGround() + "/" + controller.isMinRootHeightValid(),
                control.getCurrentLocomotionMode().name(),
                format(dt), warped + "/" + controller.isSteppedUpThisStep(),
                controller.getGroundProbeTrace().toCsv() + "|traction_legs=" + controller.getTractionLegCount()
                        + "|drop_extension=" + controller.getRequiredDropExtension()
                        + "|suspension_travel=" + controller.getDropSuspensionTravel()
                        + "|drive_extension=" + controller.getDriveExtension()
                        + "|drive_travel=" + controller.getDriveTravel()
                        + "|step_force_y=" + controller.getLastStepForce().y
                        + "|step_force_x=" + controller.getLastStepForce().x
                        + "|step_force_z=" + controller.getLastStepForce().z
                        + "|ground_y=" + controller.getGroundY() + "|smooth_ground_y=" + controller.getSmoothGroundY()
                        + "|pre_probe_bottom_y=" + controller.getPreProbeBottomY()
                        + "|controller_bottom_y=" + controller.getControllerBottomY() + "|root_y=" + rootY
                        + "|pose_root_height=" + controller.getPoseRootHeight()
                        + "|leg_height_offset=" + controller.getLegHeightOffset()
                        + "|planted_legs=" + controller.getPlantedLegCount()
                        + footDiagnostic(control)
                        + walkDiagnostic(control, dt, warped)
                        + "|min_root_height=" + (controller.isMinRootHeightValid() ? controller.getMinRootHeight() : Float.NaN)
                        + "|min_root_y=" + controller.getLastMinRootY()
                        + "|landing_speed=" + controller.getLandingSpeed()
                        + "|air_confirmed=" + controller.isAirConfirmed()
                        + "|motion_events=" + controller.motionEvents());
    }

    /** 仅在录制时外推水平落点，不写入 IK 目标。与本行根位姿同一物理步。 */
    private static String walkDiagnostic(MechaControl control, float dt, boolean warped) {
        var presenter = control.getPresentation();
        var cycle = presenter.activeWalkCycle();
        if (cycle == null || warped) return "";
        float phase = presenter.walkPhase(), rate = presenter.getWalkRate();
        var result = new StringBuilder("|walk_rate=").append(rate).append("|walk_phase=").append(phase);
        var velocity = new Vector3f();
        var body = control.getBody();
        var root = control.getLocomotion().reference();
        if (root == null || !body.walkPredictionVelocity(velocity)) return result.toString();
        // Spark 的步相已经推进，根刚体还在积分前。先按本步速度把根位置外推到同一个时刻。
        var position = root.body.getPhysicsLocationDp(null);
        double rootX = position.x + velocity.x * dt;
        double rootZ = position.z + velocity.z * dt;
        var offset = new org.joml.Vector2f();
        for (var foot : cycle.feet()) {
            float seconds = cycle.predictLanding(foot, phase, rate, body.getCurrentYaw(), velocity.x, velocity.z, offset);
            if (!Float.isFinite(seconds)) continue;
            result.append("|landing_").append(foot.hip()).append('=').append(dt + seconds)
                    .append('/').append(rootX + offset.x).append('/').append(rootZ + offset.y);
        }
        return result.toString();
    }

    /** 每个足端的物理 Y 取自本步积分前的刚体，与目标差包含关节驱动的跟随延迟。 */
    private static String footDiagnostic(MechaControl control) {
        var result = new StringBuilder();
        for (var foot : control.getLocomotion().footSamples()) {
            result.append("|foot_").append(foot.name()).append('=')
                    .append(foot.weight()).append('/').append(foot.jointWeight()).append('/').append(foot.status())
                    .append('/').append(foot.baseY()).append('/').append(foot.targetY())
                    .append('/').append(foot.solvedY()).append('/').append(foot.physicalY());
        }
        return result.toString();
    }

    private static void appendSyncedController(Session session, ArmsCore core, long wall, long nanos,
                                               long tick, long seq) {
        var data = core.getSyncedData();
        org.joml.Vector3f position = data.get(ArmsCore.DATA_POS);
        org.joml.Vector3f velocity = data.get(ArmsCore.DATA_VEL);
        Rotations yaw = data.get(ArmsCore.DATA_YAW);

        double halfYaw = Math.toRadians(yaw.getY()) * 0.5;
        Quaternion rotation = new Quaternion(0f, (float) Math.sin(halfYaw), 0f, (float) Math.cos(halfYaw));
        append(session.main, wall, nanos, tick, seq, session.side, "main", core.getAssemblyId(),
                "sync_ctrl", "DATA",
                new Vector3f(position.x, position.y, position.z), rotation,
                new Vector3f(velocity.x, velocity.y, velocity.z), null,
                format(yaw.getY()),
                data.get(ArmsCore.DATA_POSTURE),
                data.get(ArmsCore.DATA_GAIT),
                data.get(ArmsCore.DATA_VERTICAL));
    }

    /**
     * 宿主实体行：位置是实体当前坐标，附加列写 {@code xo/yo/zo}（上一 tick 的坐标）。
     * <p>
     * 结合 {@code sub}/{@code sub_old} 可以核对宿主与零件各自的插值位置。
     */
    private static void appendHost(Session session, ArmsCore core, long wall, long nanos, long tick, long seq) {
        IArmsHost host = core.getHost();
        if (host == null) return;
        var entity = host.getHostEntity();
        if (entity == null) return;
        append(session.main, wall, nanos, tick, seq, session.side, "main", core.getAssemblyId(),
                "host", "entity",
                new Vector3f((float) entity.getX(), (float) entity.getY(), (float) entity.getZ()),
                null, null, null,
                format(entity.xo), format(entity.yo), format(entity.zo), "");
    }

    private static void appendPartTransforms(Session session, ArmsCore core, long wall, long nanos,
                                             long tick, long seq, String role, boolean old) {
        var corePart = core.getCorePart();
        if (corePart == null) return;
        for (Map.Entry<String, SubPart> entry : corePart.subParts.entrySet()) {
            SubPart subPart = entry.getValue();
            Transform transform = old ? subPart.oldTransform : subPart.transform;
            if (transform == null) continue;
            append(session.main, wall, nanos, tick, seq, session.side, "main", core.getAssemblyId(),
                    role, entry.getKey(), transform.getTranslation(), transform.getRotation(),
                    null, null, old ? "oldTransform" : "transform",
                    old ? "" : Long.toString(subPart.presentationStarvedTicks()),
                    old ? "" : Long.toString(subPart.presentationSkippedSamples()),
                    old ? "" : Long.toString(subPart.presentationReserve()));
        }
    }

    /**
     * 核心 subPart 自己的同步值，也就是它这条通道的网络真值。
     * <p>
     * 与 {@code sub}（呈现位姿）和 {@code sync_ctrl}（控制器的同步值）合起来，可以分别算出
     * 「子零件通道的样本供给」与「控制器通道的样本供给」，从而判定呈现缓冲的停帧是不是供给不足。
     * 服务端同一行记的是即将发给客户端的那一份。
     */
    private static void appendSubPartRaw(Session session, ArmsCore core, long wall, long nanos,
                                         long tick, long seq) {
        var corePart = core.getCorePart();
        if (corePart == null) return;
        for (Map.Entry<String, SubPart> entry : corePart.subParts.entrySet()) {
            SubPart subPart = entry.getValue();
            append(session.main, wall, nanos, tick, seq, session.side, "main", core.getAssemblyId(),
                    "sub_raw", entry.getKey(), subPart.getPosition(), subPart.getRotation(),
                    null, null, "DATA_POS", "", "", "");
        }
    }

    /**
     * 控制器呈现缓冲的右端，也就是客户端模型每 tick 取到的那个位置
     * （{@code common/control/presentation/MechaBodyAnimation.java#updateClientInputs}），外加该缓冲的三个计数。
     * <p>
     * 与 {@code sub} 行对照即可看出「模型」与「SubPart 调试框」这两条呈现时间轴各自停在哪里：
     * 两条轴的滞后期望相同，实际偏移随各自的停帧节奏摆动。
     */
    private static void appendPresentation(Session session, ArmsCore core, long wall, long nanos,
                                           long tick, long seq) {
        org.joml.Vector3f position = new org.joml.Vector3f();
        if (!core.lerpPresentationPosition(1f, position)) return;
        double halfYaw = Math.toRadians(core.lerpPresentationYaw(1f)) * 0.5;
        Quaternion rotation = new Quaternion(0f, (float) Math.sin(halfYaw), 0f, (float) Math.cos(halfYaw));
        append(session.main, wall, nanos, tick, seq, session.side, "main", core.getAssemblyId(),
                "pres_ctrl", "DATA",
                new Vector3f(position.x, position.y, position.z), rotation, null, null,
                Long.toString(core.presentationStarvedTicks()),
                Long.toString(core.presentationSkippedSamples()),
                Long.toString(core.presentationReserve()), "");
    }

    /**
     * 写一行。任一位姿缺失时写 {@code NaN}，保持列数不变。
     */
    private static void append(QueuedCsvWriter out, long wall, long nanos, long tick, long seq,
                               String side, String lane, UUID assembly, String role, String name,
                               @Nullable Vector3f location, @Nullable Quaternion rotation,
                               @Nullable Vector3f linear, @Nullable Vector3f angular,
                               String extra1, String extra2, String extra3, String extra4) {
        append(out, wall, nanos, tick, seq, side, lane, assembly, role, name,
                location, rotation, linear, angular, extra1, extra2, extra3, extra4, "");
    }

    private static void append(QueuedCsvWriter out, long wall, long nanos, long tick, long seq,
                               String side, String lane, UUID assembly, String role, String name,
                               @Nullable Vector3f location, @Nullable Quaternion rotation,
                               @Nullable Vector3f linear, @Nullable Vector3f angular,
                               String extra1, String extra2, String extra3, String extra4,
                               String supportDiagnostic) {
        double x = location == null ? Double.NaN : location.x;
        double y = location == null ? Double.NaN : location.y;
        double z = location == null ? Double.NaN : location.z;
        double qx = rotation == null ? Double.NaN : rotation.getX();
        double qy = rotation == null ? Double.NaN : rotation.getY();
        double qz = rotation == null ? Double.NaN : rotation.getZ();
        double qw = rotation == null ? Double.NaN : rotation.getW();
        double vx = linear == null ? Double.NaN : linear.x;
        double vy = linear == null ? Double.NaN : linear.y;
        double vz = linear == null ? Double.NaN : linear.z;
        double wx = angular == null ? Double.NaN : angular.x;
        double wy = angular == null ? Double.NaN : angular.y;
        double wz = angular == null ? Double.NaN : angular.z;

        out.offer(String.format(Locale.ROOT, ROW_FORMAT,
                wall, nanos, tick, seq, side, lane, assembly, role, name,
                x, y, z, qx, qy, qz, qw, vx, vy, vz, wx, wy, wz,
                extra1, extra2, extra3, extra4, supportDiagnostic));
    }

    private static String format(double value) {
        return String.format(Locale.ROOT, "%.6f", value);
    }

    // ==========================================
    // 会话与通道
    // ==========================================

    private static @Nullable Session open(String side) {
        try {
            QueuedCsvWriter physics = openChannel(side, "physics");
            try {
                QueuedCsvWriter main = openChannel(side, "main");
                return new Session(side, physics, main);
            } catch (IOException failure) {
                try { physics.close(); } catch (IOException closeFailure) { failure.addSuppressed(closeFailure); }
                throw failure;
            }
        } catch (IOException e) {
            ARMS.LOGGER.error("[ARMS-Core] 无法创建 {} 录制文件: {}", side, e.toString());
            return null;
        }
    }

    private static QueuedCsvWriter openChannel(String side, String lane) throws IOException {
        Path directory = FMLPaths.GAMEDIR.get().resolve("logs/arms_core");
        return QueuedCsvWriter.open(directory, side + "-" + lane + "-"
                + FILE_STAMP.format(LocalDateTime.now()), HEADER, 65536);
    }

    /** 一端一次录制的两条通道与各自的序号。 */
    private static final class Session {
        private final String side;
        private final QueuedCsvWriter physics;
        private final QueuedCsvWriter main;
        private final AtomicLong physicsSeq = new AtomicLong();
        private final AtomicLong mainSeq = new AtomicLong();

        private Session(String side, QueuedCsvWriter physics, QueuedCsvWriter main) {
            this.side = side;
            this.physics = physics;
            this.main = main;
        }

        private String describe() {
            return side + " 录制中：physics=" + physics.path() + "（" + physics.samples() + " 行）"
                    + "，main=" + main.path() + "（" + main.samples() + " 行）";
        }

        private boolean overflowReported;

        private void flush() {
            try { physics.flush(); main.flush(); }
            catch (IOException failure) {
                ARMS.LOGGER.error("位姿记录写盘失败", failure);
                close();
            }
            if (!overflowReported && physics.dropped() + main.dropped() > 0) {
                overflowReported = true;
                ARMS.LOGGER.warn("位姿记录队列溢出，文件不完整：{}", describe());
            }
        }

        private void close() {
            for (QueuedCsvWriter channel : new QueuedCsvWriter[]{physics, main}) {
                try { channel.close(); }
                catch (IOException failure) { ARMS.LOGGER.error("位姿记录关闭失败 {}", channel.path(), failure); }
            }
        }
    }

}
