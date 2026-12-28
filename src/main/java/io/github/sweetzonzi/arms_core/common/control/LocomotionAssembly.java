package io.github.sweetzonzi.arms_core.common.control;

import cn.solarmoon.spark_core.animation.skeleton.SkeletonInstance;
import cn.solarmoon.spark_core.animation.skeleton.SkeletonPose;
import cn.solarmoon.spark_core.animation.skeleton.ik.IKStatus;
import com.jme3.bullet.collision.shapes.BoxCollisionShape;
import com.jme3.bullet.collision.shapes.CompoundCollisionShape;
import com.jme3.bullet.collision.shapes.MultiSphere;
import com.jme3.bullet.collision.shapes.infos.ChildCollisionShape;
import com.jme3.math.Quaternion;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.SkimDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.util.control.WheelDrive;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyTopology;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointGraph;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.subsystem.JointDriverSubsystem;
import jme3utilities.math.MyQuaternion;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 从控制参考根沿关节汇总运动能力。宿主在装配变更时调用 {@link #bind}，
 * 物理线程在选择模式前调用 {@link #refresh}，混合姿态写入伺服后才求支撑高度。
 */
public final class LocomotionAssembly {
    private static final class Node {
        final SubPart subPart;
        final Matrix4f pose = new Matrix4f();
        final GravityLoad gravity = new GravityLoad();
        final @Nullable JointDriverSubsystem gravityDriver;
        Node parent;
        JointGraph.Edge incoming;
        JointTargetPose solver;
        LegIk foot;
        boolean connected;
        boolean powered;
        boolean sampled;

        Node(JointGraph.Node node, Node[] order) {
            subPart = node.part;
            parent = node.parent == null ? null : order[node.parent.index];
            incoming = node.incoming;
            gravityDriver = findGravityDriver(node);
        }

        /** 只有桥边有唯一的下游负载。闭环内部及驱动器冲突的挂点均不分配前馈。 */
        private static @Nullable JointDriverSubsystem findGravityDriver(JointGraph.Node node) {
            if (!node.isBridge()) return null;
            var drive = node.incoming.drive();
            var assembly = node.part.part.assembly;
            if (drive == null || assembly == null) return null;
            var drivers = assembly.getSubsystemController().jointDrivers(drive);
            if (drivers.size() != 1) return null;
            var driver = drivers.getFirst();
            for (var axis : driver.attr.staticAttribute.axes.values()) {
                if (axis.maxFeedforward() > 0f) return driver;
            }
            return null;
        }

        boolean available(Node root) {
            return subPart.part.assembly == root.subPart.part.assembly
                    && (!(subPart.part instanceof BodyPart body) || !body.isDisposed());
        }
    }

    /** 球心或盒顶点，坐标已转换到 SubPart 质心系。盒顶点只在绑定时展开。 */
    record SupportShape(Vector3f[] points, float radius) {
        static SupportShape from(ChildCollisionShape child, float wheelRadius) {
            var center = child.copyOffset(null);
            if (wheelRadius > 0f) return new SupportShape(new Vector3f[]{center}, wheelRadius);
            if (child.getShape() instanceof MultiSphere sphere && sphere.countSpheres() == 1) {
                // MM 每个 sphere cube 生成一个局部中心为零的单球。
                return new SupportShape(new Vector3f[]{center}, sphere.getRadius(0));
            }
            if (child.getShape() instanceof BoxCollisionShape box) {
                var half = box.getHalfExtents(null);
                var rotation = child.copyRotation(null);
                var corners = new Vector3f[8];
                for (int i = 0; i < corners.length; i++) {
                    var point = new Vector3f((i & 1) == 0 ? -half.x : half.x,
                            (i & 2) == 0 ? -half.y : half.y, (i & 4) == 0 ? -half.z : half.z);
                    corners[i] = MyQuaternion.rotate(rotation, point, point).addLocal(center);
                }
                return new SupportShape(corners, 0f);
            }
            throw new IllegalArgumentException("无法采样支撑形状 " + child.getShape());
        }

        float lowestY(Matrix4f pose) {
            float low = Float.POSITIVE_INFINITY;
            for (var v : points) {
                low = Math.min(low, pose.m01() * v.x + pose.m11() * v.y + pose.m21() * v.z);
            }
            return pose.m31() + low - radius;
        }

        /** 沿机体前后方向做足底覆盖采样时的单侧偏移（m），留出边缘缩进避免擦棱误判。 */
        float footprintReach() {
            if (radius > 0f) return 0.8f * radius;
            if (points.length <= 1) return 0f;
            float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (var v : points) {
                minZ = Math.min(minZ, v.z);
                maxZ = Math.max(maxZ, v.z);
            }
            return Math.min(0.10f, 0.4f * (maxZ - minZ));
        }
    }

    private record Support(Node node, int modes, SupportShape shape, long hitBoxId) {}

    /** 物理线程按需采集。基础、目标、解算和物理末端均为世界坐标，轮足使用轮心。 */
    public record FootSample(String name, float weight, float jointWeight,
                             IKStatus status,
                             float baseY, float targetY,
                             float solvedX, float solvedY, float solvedZ,
                             float physicalX, float physicalY, float physicalZ,
                             float radius, boolean locked) {}

    public List<FootSample> footSamples() {
        return feet.stream().map(foot -> foot.ik.sample()).toList();
    }

    private record Foot(Node knee, Support support, boolean wheel, LegIk ik) {}
    private record FrameGaitData(Map<String, WalkCycle> cycles, WalkCycleLoader.IdleStand idleStand) {
        static final FrameGaitData EMPTY = new FrameGaitData(Map.of(), WalkCycleLoader.IdleStand.EMPTY);
    }
    private final List<Foot> feet = new ArrayList<>();
    private final FootGaitCoordinator footGait = new FootGaitCoordinator();

    // 主线程每刻至多预约一次。只有物理线程访问协调器和地形探针，跨线程只传不可变快照。
    private @Nullable UUID footprintViewer;
    private volatile boolean footprintRequested;
    private volatile List<WalkFootprint> footprints = List.of();

    public void setFootprintViewer(@Nullable UUID viewer) {
        footprintViewer = viewer;
        footprints = List.of();
        footprintRequested = viewer != null;
    }

    public @Nullable List<WalkFootprint> pollFootprints(@Nullable UUID host) {
        if (footprintViewer == null) return null;
        if (!footprintViewer.equals(host)) {
            setFootprintViewer(null);
            return null;
        }
        if (footprintRequested) return null;
        var snapshot = footprints;
        footprintRequested = true;
        return snapshot;
    }

    private @Nullable List<WalkFootprint> stepFootprints = List.of();

    /** 物理线程在提交 IK 后读取。调试录制和显示取同一物理步时只需一次地形采样。 */
    public List<WalkFootprint> debugWalkFootprints() {
        if (stepFootprints == null) stepFootprints = WalkFootprint.capture(footGait, walkInputs);
        return stepFootprints;
    }

    private void clearGait() {
        footGait.clear();
        stepFootprints = List.of();
        footprints = List.of();
        footprintRequested = false;
    }
    private final List<FootGaitCoordinator.FootInput> walkInputs = new ArrayList<>();
    // 仅保留已发布素体的共享数据，值中没有部件、世界或物理对象。
    private static final Map<ArmsFrame, FrameGaitData> FRAME_GAIT_DATA =
            Collections.synchronizedMap(new IdentityHashMap<>());
    // 同一素体共享曲线和接触事件，成员 UUID 与轨道归属只在本装配有效。
    private record WalkBinding(FrameGaitData gait, Map<UUID, Map<String, Integer>> groups, List<String> hips) {
        static final WalkBinding EMPTY = new WalkBinding(FrameGaitData.EMPTY, Map.of(), List.of());
    }
    private volatile WalkBinding walkBinding = WalkBinding.EMPTY;

    public static void clearFrameCycles() { FRAME_GAIT_DATA.clear(); }

    /** 按实际播放片段名查询，缺片或无法推断时没有条目。 */
    public Map<String, WalkCycle> walkCycles() { return walkBinding.gait.cycles(); }

    /** 返回该成员的独占轨道到足索引的绑定。未出现的骨骼使用共享时钟。 */
    public Map<String, Integer> walkTrackGroups(UUID part) {
        return walkBinding.groups.getOrDefault(part, Map.of());
    }

    /** 同一份装配快照中的腿部挂点，顺序与网络字节、轨道表一致。 */
    public List<String> walkHips() { return walkBinding.hips; }

    private WalkBinding bindWalkTracks(FrameGaitData data) {
        if (root == null || feet.isEmpty()) return WalkBinding.EMPTY;
        var groups = new HashMap<UUID, Map<String, Integer>>();
        var parent = new HashMap<String, String>();
        var hips = new HashMap<Integer, String>();
        var model = root.subPart.part.modelController.getModel().getOrigin();
        for (var bone : model.getBones().values()) parent.put(bone.getName(), bone.getParentName());
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            if (!LocomotionMode.WALK.availableIn(foot.support.modes)) continue;
            var locator = model.getLocators().get(foot.ik.hipName());
            if (locator != null) hips.put(i, locator.getBone().getName());
            // 受支持的腿部件只有一个独立末端。整件局部轨道（含附属装甲）跟随该腿。
            var leg = foot.knee.subPart.part;
            if (leg == root.subPart.part) continue;
            var indices = new HashMap<String, Integer>();
            for (var name : leg.getBones().keySet()) indices.put(name, i);
            groups.put(leg.uuid, Map.copyOf(indices));
        }
        groups.put(root.subPart.part.uuid, WalkCycleLoader.exclusiveBranches(parent, hips));
        return new WalkBinding(data, Map.copyOf(groups), feet.stream().map(foot -> foot.ik.hipName()).toList());
    }

    /**
     * 仅在服务端录制时调用。物理步开始时的髋、IK 前足端和 IK 后足端都是世界坐标（m）。
     * 比较积分后的实足与髋时，取下一物理步的髋，跳过传送和装配切换边界。
     */
    public void appendWalkForecast(StringBuilder out, List<FootSample> samples) {
        footGait.plan.appendForecast(out);
        var schedule = footGait.scheduler;
        if (schedule.enabled()) {
            out.append("|walk_clock=").append(schedule.clock()).append('/').append(schedule.pose.phase())
                    .append('/').append(schedule.pose.coherence()).append('/').append(schedule.pose.count());
        }
        for (int i = 0; i < Math.min(samples.size(), walkInputs.size()); i++) {
            var in = walkInputs.get(i);
            if (!in.available || !feet.get(i).ik.isWalkRequested()) continue;
            var sample = samples.get(i);
            var st = footGait.state(i);
            var slot = footGait.scheduler.slot(i);
            out.append("|walk_event_").append(in.hip).append('=').append(st.sequence).append('/')
                    .append(st.mode == FootGaitCoordinator.Mode.SWINGING && st.progress >= 1f
                            ? "PENDING" : st.mode.name()).append('/').append(st.window).append('/').append(slot.reason).append('/')
                    .append(slot.foot == null ? -1f : slot.sample).append('/')
                    .append(slot.foot == null || !Float.isFinite(slot.deadline) ? -1f : slot.deadline);
            if (schedule.opening() && slot.foot != null && slot.openingMinimum > 0f) {
                out.append("|walk_open_").append(in.hip).append('=')
                        .append(Float.isFinite(slot.openingHold) ? slot.openingHold : -1f).append('/')
                        .append(slot.openingTime).append('/').append(slot.openingMinimum).append('/').append(slot.openingSide);
            }
            if (st.contact != 0) out.append("|walk_contact_").append(in.hip).append('=').append(st.contact);
            out.append("|walk_pose_").append(in.hip).append('=')
                    .append(in.hipX).append('/').append(in.hipY).append('/').append(in.hipZ).append('/')
                    .append(in.animX).append('/').append(in.animY).append('/').append(in.animZ).append('/')
                    .append(sample.solvedX()).append('/').append(sample.solvedY()).append('/').append(sample.solvedZ());
        }
    }

    /** 上一物理步的支撑行程对同一片段的步频约束。 */
    public float fitWalkRate(WalkCycle clip, double speed, float base) {
        return footGait.plan.fitRate(clip, speed, base);
    }

    /** 按加载期 {@code idle} 静立脚底高度计算的目标站高偏移（m），未采样时返回 NaN。 */
    float idleSupportOffsetY(float halfHeight) {
        float low = walkBinding.gait.idleStand().lowestSoleY();
        return Float.isFinite(low) ? -halfHeight - low : Float.NaN;
    }

    /** 装配加载完成时调用，已入场的身体仅在物理线程重载。一次发布整份结果。 */
    public void loadWalkCycles(@Nullable ArmsFrame template) {
        try {
            // 客户端只需要骨骼归属。结构边已有两端挂点，无需物理关节或原片步态分析。
            if (root != null && root.subPart.part.getLevel().isClientSide()) {
                walkBinding = bindWalkTracks(FrameGaitData.EMPTY);
                return;
            }
            var data = template == null ? buildGaitData()
                    : FRAME_GAIT_DATA.computeIfAbsent(template, ignored -> buildGaitData());
            var binding = bindWalkTracks(data);
            clearGait();
            for (var foot : feet) {
                var rest = data.idleStand().restOffsets().get(foot.ik.hipName());
                if (rest != null) foot.ik.setRestOffset(rest.x, rest.y);
                else foot.ik.setRestOffset(Float.NaN, Float.NaN);
            }
            walkBinding = binding;
        } catch (RuntimeException error) {
            clearGait();
            for (var foot : feet) foot.ik.setRestOffset(Float.NaN, Float.NaN);
            walkBinding = WalkBinding.EMPTY;
            ARMS.LOGGER.warn("无法绑定步态分析所需的腿部关节", error);
        }
    }

    private FrameGaitData buildGaitData() {
        if (root == null || feet.isEmpty()) return FrameGaitData.EMPTY;
        var legs = new ArrayList<WalkCycleLoader.Leg>();
        for (var foot : feet) {
            if (!LocomotionMode.WALK.availableIn(foot.support.modes)) continue;
            var chain = foot.ik.bindChain(false);
            if (chain == null) continue;
            var shapes = new ArrayList<SupportShape>();
            for (var support : supports) {
                if (support.node == foot.support.node && LocomotionMode.WALK.availableIn(support.modes)) {
                    shapes.add(support.shape);
                }
            }
            legs.add(new WalkCycleLoader.Leg(foot.ik, chain, foot.knee.subPart, shapes));
        }
        if (legs.isEmpty()) return FrameGaitData.EMPTY;
        return new FrameGaitData(
                WalkCycleLoader.load(root.subPart, legs),
                WalkCycleLoader.sampleIdleStand(root.subPart, legs));
    }

    /** 按部件归组，多个支持轮分摊同一条腿的出力，力臂取有效轮心的平均值。 */
    private record WheelLeg(Node root, LegDriveAttr attr, List<Support> wheels) {}

    private final List<WheelLeg> wheelLegs = new ArrayList<>();
    private final List<WheelDrive.Leg> poweredLegs = new ArrayList<>();
    private final Transform wheelPose = new Transform();
    private final Vector3f wheelCenter = new Vector3f();

    private final Map<SubPart, Node> members = new IdentityHashMap<>();
    private final ArrayDeque<Node> pending = new ArrayDeque<>();
    private final List<Support> supports = new ArrayList<>();
    /** 完好连通的地效悬浮部件及其配置。 */
    public record SkimPart(BodyPart part, SkimDriveAttr attr) {}

    /** 完好连通的自由悬浮部件及其配置。 */
    public record HoverPart(BodyPart part, HoverDriveAttr attr) {}

    private final List<LegDriveAttr> legs = new ArrayList<>();
    private final List<LegDriveAttr> view = Collections.unmodifiableList(legs);
    private final List<SkimPart> skimParts = new ArrayList<>();
    private final List<SkimPart> skimView = Collections.unmodifiableList(skimParts);
    private final List<HoverPart> hoverParts = new ArrayList<>();
    private final List<HoverPart> hoverView = Collections.unmodifiableList(hoverParts);
    private final List<SkimDriveAttr> skimAttrs = new ArrayList<>();
    private final List<SkimDriveAttr> skimAttrView = Collections.unmodifiableList(skimAttrs);
    private final List<HoverDriveAttr> hoverAttrs = new ArrayList<>();
    private final List<HoverDriveAttr> hoverAttrView = Collections.unmodifiableList(hoverAttrs);
    private JointGraph graph;
    private Node[] order = new Node[0];
    /** 树形装配直接复用 order，闭环装配按当前物理连通路径填充。 */
    private Node[] loadOrder = order;
    private int loadCount;
    private final Quaternion loadRotation = new Quaternion();
    private final Vector3f pivotOffset = new Vector3f();
    private boolean hasGravityDrivers;
    private boolean cyclic;
    private Node root;
    private final Matrix4f initialPose = new Matrix4f();
    private boolean declared;
    /** 拆掉最后一个支撑件后仍记得需要实体腿，避免退回无腿也能站立的默认素体。 */
    private boolean usesFootShapes;
    private List<LegDriveAttr> fallback = List.of();
    final AssemblyMotion motion = new AssemblyMotion();
    private int modes;

    /** 宿主在成员和接线就绪后绑定。只展开参考根所在分量，保留运动能力声明以判断无腿状态。 */
    public void bind(SubPart reference, AssemblyTopology<?> topology, List<LegDriveAttr> legacyLegs) {
        graph = topology.joints();
        var tree = graph.rootedAt(reference);
        cyclic = !tree.extraEdges().isEmpty();
        members.clear();
        hasGravityDrivers = false;
        supports.clear();
        wheelLegs.clear();
        feet.clear();
        clearGait();
        walkInputs.clear();
        walkBinding = WalkBinding.EMPTY;
        order = new Node[tree.order().size()];
        loadOrder = cyclic ? new Node[order.length] : order;
        loadCount = cyclic ? 0 : order.length;
        for (var source : tree.order()) {
            var node = new Node(source, order);
            order[source.index] = node;
            members.put(node.subPart, node);
            hasGravityDrivers |= node.gravityDriver != null;
        }
        root = order[0];
        // 身体快照保留安装序。独占轨道和相位数组都按此顺序排列。
        for (var part : topology.nodes()) {
            if (!(part instanceof BodyPart body)) continue;
            var attr = body.type.locomotion(body.variantName);
            // 曾经声明过运动能力的控制器拆掉最后一块驱动件后也不能恢复兼容步行出力。
            declared |= !attr.isEmpty();
            var wheels = new ArrayList<Support>();
            int firstFoot = feet.size();
            attr.supports().forEach((name, support) -> {
                int mask = 0;
                if (attr.walk().isPresent() && attr.walk().get().supports().contains(name)) mask |= LocomotionMode.WALK.bit();
                if (attr.drive().isPresent() && attr.drive().get().supports().contains(name)) mask |= LocomotionMode.DRIVE.bit();
                if (attr.skim().isPresent() && attr.skim().get().supports().contains(name)) mask |= LocomotionMode.SKIM.bit();
                if (mask != 0) bindSupport(body, support, mask, wheels);
            });
            // 同一部件声明多个独立落点时，没有足够信息挑选唯一的驱动目标。
            if (feet.size() > firstFoot + 1) feet.subList(firstFoot, feet.size()).clear();
            var legRoot = members.get(body.rootSubPart);
            if (!wheels.isEmpty() && legRoot != null) {
                wheelLegs.add(new WheelLeg(legRoot, attr.drive().orElseThrow().leg(), wheels));
            }
        }
        for (var foot : feet) foot.support.node.foot = foot.ik;
        fallback = declared ? List.of() : List.copyOf(legacyLegs);
        if (!reference.part.getLevel().isClientSide()) refresh();
    }

    private void bindSupport(BodyPart body, LocomotionAttr.Support support, int mask, List<Support> wheels) {
        var part = body.subParts.get(support.subPart());
        usesFootShapes = true;
        var node = members.get(part);
        if (node == null) return;
        String name = support.hitBox();
        boolean wheel = "wheel".equals(part.attr.hitBoxes.get(name).shapeType);
        var shape = (CompoundCollisionShape) part.body.getCollisionShape();
        int before = supports.size();
        for (var child : shape.listChildren()) {
            long id = child.getShape().nativeId();
            if (!name.equals(part.attr.getHitBoxName(id))) continue;
            if (wheel && !part.isWheelSurface(id)) continue;
            var geometry = SupportShape.from(child, wheel ? part.getWheelRadius(id) : 0f);
            var bound = new Support(node, mask, geometry, id);
            supports.add(bound);
            if (wheel && LocomotionMode.DRIVE.availableIn(mask)) wheels.add(bound);
        }
        if (before == supports.size()) throw new IllegalArgumentException("找不到支撑形状 " + name);
        var thigh = members.get(body.rootSubPart);
        var knee = wheel ? node.parent : node;
        if (cyclic || thigh == null || thigh.parent != root || knee == null || knee.parent != thigh
                || thigh.incoming.drive() == null || knee.incoming.drive() == null) return;
        // 一个命中箱可以含多个盒，取绑定姿态最低盒的底面中心。轮轴的目标固定在轮心。
        initialPose.identity();
        var lowest = supports.get(before);
        for (int i = before + 1; i < supports.size(); i++) {
            var other = supports.get(i);
            if (other.shape.lowestY(initialPose) < lowest.shape.lowestY(initialPose)) lowest = other;
        }
        var points = lowest.shape.points;
        var tip = new org.joml.Vector3f();
        for (var point : points) tip.add(point.x, point.y, point.z);
        tip.div(points.length);
        if (points.length > 1) tip.y = lowest.shape.lowestY(initialPose);
        var ik = new LegIk(thigh.incoming.drive(), part, tip, lowest.shape);
        feet.add(new Foot(knee, lowest, wheel, ik));
    }

    boolean hasFeet() { return !feet.isEmpty(); }

    WalkTrajectory walkTrajectory() { return footGait.plan.trajectory(); }

    void prepareFeet(LegIk.Frame frame, boolean enabled) {
        stepFootprints = List.of();
        boolean stepping = enabled && frame.mode == LocomotionMode.WALK && (frame.plant || frame.walking);
        if (!stepping) clearGait();
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            var support = foot.support;
            boolean available = enabled && frame.mode.availableIn(support.modes)
                    && (frame.mode != LocomotionMode.DRIVE || foot.wheel)
                    && support.node.powered && support.node.subPart.getHitBox(support.hitBoxId).isActive();
            foot.ik.requestPose(frame, foot.knee.incoming.joint(), available);
        }
        if (!stepping) {
            if (frame.presenter != null) frame.presenter.releaseWalk();
            return;
        }
        while (walkInputs.size() < feet.size()) walkInputs.add(new FootGaitCoordinator.FootInput());
        if (walkInputs.size() > feet.size()) walkInputs.subList(feet.size(), walkInputs.size()).clear();
        boolean requested = false;
        for (int i = 0; i < feet.size(); i++) {
            feet.get(i).ik.prepareStepInput(walkInputs.get(i));
            requested |= walkInputs.get(i).available;
        }
        if (!requested) {
            if (frame.presenter != null) frame.presenter.releaseWalk();
            return;
        }
        var plan = footGait.plan;
        plan.motion(frame.root.x, frame.root.z, frame.rootYaw, frame.walkVelocity.x,
                frame.walkVelocity.z, frame.yawRate, frame.yaw, frame.steeringSpeed);
        plan.rhythm(frame.walkCycle(), walkCycles().get("walk"), Float.NaN, frame.walkRate(),
                frame.walkPathScale, frame.travelling, frame.running, frame.dt);
        footGait.prepare(walkInputs, frame.dt);
        var schedule = footGait.scheduler;
        if (frame.presenter != null && frame.walkCycle() != null && schedule.enabled()) {
            frame.presenter.sampleWalk(schedule.pose.phase(), schedule.samples(), schedule.pose.rate());
        } else if (frame.presenter != null) frame.presenter.releaseWalk();
    }

    public void submitFootTargets(SkeletonInstance rig) {
        LegIk.Frame frame = null;
        for (int i = 0; i < feet.size(); i++) {
            var ik = feet.get(i).ik;
            if (ik.isWalkRequested()) {
                frame = ik.currentFrame();
                break;
            }
        }
        if (frame != null) {
            for (int i = 0; i < feet.size(); i++) {
                feet.get(i).ik.prepareWalkInput(rig, walkInputs.get(i));
            }
            footGait.advance(walkInputs, frame.dt, frame.ground);
            stepFootprints = null;
            if (footprintRequested) {
                footprints = debugWalkFootprints();
                footprintRequested = false;
            }
            for (int i = 0; i < feet.size(); i++) {
                feet.get(i).ik.applyWalkState(rig, footGait.state(i));
            }
            return;
        }
        for (int i = 0; i < feet.size(); i++) feet.get(i).ik.submitTarget(rig);
        clearGait();
    }

    public void evaluateFeet(SkeletonInstance rig) {
        for (int i = 0; i < feet.size(); i++) feet.get(i).ik.evaluate(rig);
    }

    /** 关节连通决定质量与几何，完好的路径决定主动能力。环路中一条路径损坏仍可经另一条供能。 */
    public int refresh() {
        motion.clear();
        modes = 0;
        legs.clear();
        skimParts.clear();
        hoverParts.clear();
        skimAttrs.clear();
        hoverAttrs.clear();
        if (root == null) return 0;
        if (cyclic) refreshLoop();
        for (var node : order) {
            if (!cyclic) {
                // 父节点在前。损坏保留质量，只有失去物理连接才摘除整条下游支路。
                node.connected = node == root || node.parent.connected && node.available(root)
                        && node.incoming.joint() != null;
                node.powered = node.connected && (node == root || node.parent.powered) && !node.subPart.isDestroyed();
            }
            if (node.connected) motion.add(node.subPart.body, node.gravity.weight);
            if (!node.powered) continue;
            var child = node.subPart;
            if (child.part instanceof BodyPart body && child == body.rootSubPart) {
                var attr = body.type.locomotion(body.variantName);
                modes |= attr.mask();
                if (attr.walk().isPresent()) legs.add(attr.walk().get().leg());
                if (attr.skim().isPresent()) {
                    var skim = attr.skim().get().skim();
                    skimParts.add(new SkimPart(body, skim));
                    skimAttrs.add(skim);
                }
                if (attr.hover().isPresent()) {
                    var hover = attr.hover().get().hover();
                    hoverParts.add(new HoverPart(body, hover));
                    hoverAttrs.add(hover);
                }
            }
        }
        if (!fallback.isEmpty()) {
            modes = LocomotionMode.WALK.bit();
            legs.addAll(fallback);
        }
        return modes;
    }

    /**
     * 按有效动力路径和轮胎几何筛选轮组，牵引力臂取实际刚体位置。整机的接地许可由控制器判定。
     * @param com 连通装配质心（m）
     * @param forward 机体水平单位前轴
     * @return 本步有效的轮足列表，下次采样时复用
     */
    List<WheelDrive.Leg> poweredWheels(Vector3f com, Vector3f forward) {
        poweredLegs.clear();
        for (var leg : wheelLegs) {
            if (!leg.root.powered || leg.root.subPart.isDestroyed()) continue;
            double arm = 0;
            int count = 0;
            for (var wheel : leg.wheels) {
                var part = wheel.node.subPart;
                if (!wheel.node.powered || part.isDestroyed() || !part.getHitBox(wheel.hitBoxId).isActive()) continue;
                part.body.getTransform(wheelPose);
                MyQuaternion.rotate(wheelPose.getRotation(), wheel.shape.points[0], wheelCenter)
                        .addLocal(wheelPose.getTranslation());
                arm += (wheelCenter.x - com.x) * forward.z - (wheelCenter.z - com.z) * forward.x;
                count++;
            }
            if (count > 0) poweredLegs.add(new WheelDrive.Leg(leg.attr, arm / count));
        }
        return poweredLegs;
    }

    /** 有闭环时分别求物理连通与完好路径。几何沿一条有效路径传递，供能可绕开受损节点。 */
    private void refreshLoop() {
        loadCount = 0;
        for (var node : order) {
            node.connected = node.powered = false;
            node.parent = null;
            node.incoming = null;
        }
        root.connected = true;
        traverseLoop(false);
        if (!root.subPart.isDestroyed()) {
            root.powered = true;
            traverseLoop(true);
        }
    }

    private void traverseLoop(boolean power) {
        pending.add(root);
        while (!pending.isEmpty()) {
            var node = pending.removeFirst();
            // 绕行后父子顺序可能改变。负载沿物理连通路径归并，不能沿供能路径重复计重。
            if (!power) loadOrder[loadCount++] = node;
            for (var edge : graph.incidentEdges(node.subPart)) {
                var next = members.get(edge.a().subPart == node.subPart ? edge.b().subPart : edge.a().subPart);
                if (power ? next.powered || !next.connected || next.subPart.isDestroyed() : next.connected) continue;
                if (!next.available(root) || edge.joint() == null) continue;
                if (power) {
                    next.powered = true;
                } else {
                    next.connected = true;
                    next.parent = node;
                    next.incoming = edge;
                }
                pending.addLast(next);
            }
        }
    }

    /**
     * 物理线程在本步关节目标和根支撑写入后调用。损坏件和自由轮仍向上游传递重力，
     * 只有完好的驱动路径可以主动补偿。目标轴、逐轴限幅和双端反作用由关节驱动器处理。
     */
    void applyGravityFeedforward() {
        if (!hasGravityDrivers) return;
        for (int i = 0; i < loadCount; i++) {
            var node = loadOrder[i];
            if (!node.connected) continue;
            node.subPart.body.getPhysicsLocationDp(node.gravity.center);
            node.gravity.reset();
        }
        for (int i = loadCount - 1; i > 0; i--) {
            var node = loadOrder[i];
            if (!node.connected) continue;
            var parent = node.parent;
            parent.gravity.include(node.gravity);
            if (!node.powered || node.gravityDriver == null) continue;
            var joint = node.incoming.joint();
            if (joint == null) continue;
            boolean fromA = node.incoming.a().subPart == parent.subPart;
            var b = fromA ? node : parent;
            joint.getPivotB(pivotOffset);
            MyQuaternion.rotate(b.subPart.body.getPhysicsRotation(loadRotation), pivotOffset, pivotOffset);
            node.gravity.atPivotB(b.gravity.center, pivotOffset, fromA);
            node.gravityDriver.applyFeedforward(joint, node.gravity.force, node.gravity.torque);
        }
    }

    public boolean isBound() { return root != null; }

    /** 当前绑定的运动参考根 C；尚未绑定时为 {@code null}，只读。 */
    public SubPart reference() { return root == null ? null : root.subPart; }

    /** 本步物理连通的总质量（kg），包括损坏但未脱落的部件。 */
    public float supportedMass() { return motion.mass(); }

    /** 有显式足底几何的机体失去最后一条腿时，默认站高只能用于定位。 */
    boolean requiresFootShape() { return usesFootShapes; }

    /** 只读视图，有效至下一次刷新。 */
    public List<LegDriveAttr> walkingLegs() { return view; }

    /** 本步完好连通的地效悬浮部件视图（含纯水平挂件），有效至下一次刷新。 */
    public List<SkimPart> skimParts() { return skimView; }

    /** 本步完好连通的地效悬浮物理参数视图，与 {@link #skimParts()} 一一对应。 */
    public List<SkimDriveAttr> skimAttrs() { return skimAttrView; }

    /** 本步完好连通的自由悬浮部件视图（含纯水平挂件），有效至下一次刷新。 */
    public List<HoverPart> hoverParts() { return hoverView; }

    /** 本步完好连通的自由悬浮物理参数视图，与 {@link #hoverParts()} 一一对应。 */
    public List<HoverDriveAttr> hoverAttrs() { return hoverAttrView; }

    /** 是否存在可过水的有效 {@code skim} 升力源。 */
    public boolean hasSkimOverWater() {
        for (var attr : skimAttrs) {
            if (attr.providesLift() && attr.overWater()) return true;
        }
        return false;
    }

    /** 是否存在可在浸没水中工作的有效 {@code skim} 升力源。 */
    public boolean hasUnderwaterSkimLift() {
        for (var attr : skimAttrs) {
            if (attr.providesLift() && attr.worksUnderwater()) return true;
        }
        return false;
    }

    /** 是否存在可在浸没水中工作的有效 {@code hover} 升力源。 */
    public boolean hasUnderwaterHoverLift() {
        for (var attr : hoverAttrs) {
            if (attr.providesLift() && attr.worksUnderwater()) return true;
        }
        return false;
    }

    /** 本步有效 {@code skim} 升力源中的最大地效作用高度（m），无升力源时返回 0。 */
    public float maxSkimHeight() {
        float max = 0f;
        for (var attr : skimAttrs) {
            if (attr.providesLift()) max = Math.max(max, attr.maxHeight());
        }
        return max;
    }

    /** 本步有效 {@code hover} 部件中需要探测离地高度的最大距离（覆盖 IGE 与 AGL 升限），无需探测时返回 0。 */
    public float maxHoverProbeRange() {
        float max = 0f;
        for (var attr : hoverAttrs) {
            if (attr.groundEffectForce() > 0f) max = Math.max(max, attr.groundEffectHeight());
            if (attr.ceilingMode() == HoverDriveAttr.CeilingMode.AGL && attr.hasCeiling()) {
                max = Math.max(max, attr.ceiling());
            }
        }
        return max;
    }

    /**
     * 直立控制器中心到根质心的目标 Y 偏移（m）。根偏航不影响高度。
     * 无连通支撑点时返回 NaN，交由根约束采用装配默认值及根动画。
     */
    public float supportOffsetY(LocomotionMode mode, Quaternion rotation, float halfHeight) {
        return supportOffsetY(mode, rotation, halfHeight, null);
    }

    float supportOffsetY(LocomotionMode mode, Quaternion rotation, float halfHeight, @Nullable SkeletonPose basePose) {
        if (supports.isEmpty()) return Float.NaN;
        for (var node : order) node.sampled = false;
        root.pose.translationRotate(0f, 0f, 0f, rotation.getX(), rotation.getY(), rotation.getZ(), rotation.getW());
        root.sampled = true;
        float lowest = Float.POSITIVE_INFINITY;
        for (var support : supports) {
            if (!mode.availableIn(support.modes) || !support.node.connected) continue;
            var pose = sample(support.node, basePose);
            if (pose != null) lowest = Math.min(lowest, support.shape.lowestY(pose));
        }
        return Float.isFinite(lowest) ? -halfHeight - lowest : Float.NaN;
    }

    /**
     * 按各支撑刚体当前实际位姿求入世前的站高偏移（m），与运行时 FK 共用
     * {@code -半高 - 最低支撑点相对 C 的竖直坐标}。连通性与逐件能力取自最近一次 {@link #refresh()}。
     * 供尚未写入任何伺服目标的初始布放使用，不会修改节点的 FK 缓存。
     *
     * @param mode       初始有效运动模式
     * @param halfHeight 控制器半高（m）
     * @return 根相对控制器中心的竖直偏移；没有声明支撑几何、模式无对应支撑或目标均不连通时为 NaN
     */
    public float initialSupportOffsetY(LocomotionMode mode, float halfHeight) {
        if (root == null || supports.isEmpty()) return Float.NaN;
        float lowest = Float.POSITIVE_INFINITY;
        for (var support : supports) {
            if (!mode.availableIn(support.modes) || !support.node.connected) continue;
            Transform actual = support.node.subPart.body.getTransform(null);
            Vector3f translation = actual.getTranslation();
            Quaternion rotation = actual.getRotation();
            initialPose.translationRotate(translation.x, translation.y, translation.z,
                    rotation.getX(), rotation.getY(), rotation.getZ(), rotation.getW());
            lowest = Math.min(lowest, support.shape.lowestY(initialPose));
        }
        if (!Float.isFinite(lowest)) return Float.NaN;
        float referenceY = root.subPart.body.getTransform(null).getTranslation().y;
        return -halfHeight - (lowest - referenceY);
    }

    private Matrix4f sample(Node node, @Nullable SkeletonPose basePose) {
        if (!node.sampled) {
            var base = basePose == null || node.foot == null ? null : node.foot.basePose(basePose);
            if (base != null) {
                root.pose.mul(base, node.pose);
                node.sampled = true;
                return node.pose;
            }
            var parent = sample(node.parent, basePose);
            var edge = node.incoming;
            var joint = edge.joint();
            if (parent == null || joint == null) return null;
            if (node.solver == null) node.solver = new JointTargetPose();
            node.solver.compose(parent, joint, edge.drive(), edge.a().subPart == node.parent.subPart, node.pose);
            node.sampled = true;
        }
        return node.pose;
    }
}
