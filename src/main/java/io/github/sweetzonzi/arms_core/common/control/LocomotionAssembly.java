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
import com.simsilica.mathd.Vec3d;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.control.attr.HoverDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LegDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.LocomotionAttr;
import io.github.sweetzonzi.arms_core.common.control.attr.SkimDriveAttr;
import io.github.sweetzonzi.arms_core.common.control.state.domain.Gait;
import io.github.sweetzonzi.arms_core.common.control.state.domain.LocomotionMode;
import io.github.sweetzonzi.arms_core.common.part.ArmsFrame;
import io.github.sweetzonzi.arms_core.common.part.BodyPart;
import io.github.sweetzonzi.arms_core.util.control.WheelDrive;
import io.github.sweetzonzi.machine_max.common.mech.assembly.AssemblyTopology;
import io.github.sweetzonzi.machine_max.common.mech.assembly.JointGraph;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.interact.HitBox;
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
        SupportShape walkShape;
        final SubPart subPart;
        final Matrix4f pose = new Matrix4f();
        final GravityLoad gravity = new GravityLoad();
        float branchMass;
        final @Nullable JointDriverSubsystem gravityDriver;
        Node parent;
        JointGraph.Edge incoming;
        JointTargetPose solver;
        LegIk foot;
        boolean connected;
        boolean powered;
        boolean pushOffContact;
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
    record SupportShape(Vector3f[] points, float radius, org.joml.Vector3fc wheelAxis, float treadWidth) {
        SupportShape(Vector3f[] points, float radius) {
            this(points, radius, null, 0);
        }

        /** 固定接触盒以中性位朝下的面为切面。真实盒仍供碰撞和站高检测。 */
        SupportShape inscribedBall(Matrix4f neutral) {
            if (points.length != 8) return this;
            Vector3f normal = new Vector3f();
            float radius = Float.POSITIVE_INFINITY, alignment = 0, depth = 0;
            for (int i = 1; i <= 4; i <<= 1) {
                var axis = points[i].subtract(points[0]);
                float half = axis.length() * .5f;
                if (!(half > 0)) return this;
                radius = Math.min(half, radius);
                axis.multLocal(.5f / half);
                float y = neutral.m01() * axis.x + neutral.m11() * axis.y + neutral.m21() * axis.z;
                if (Math.abs(y) > alignment) {
                    alignment = Math.abs(y);
                    normal.set(axis).multLocal(Math.signum(y));
                    depth = half;
                }
            }
            var center = points[0].add(points[7]).multLocal(.5f).addLocal(normal.mult(radius - depth));
            return new SupportShape(new Vector3f[]{center}, radius);
        }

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

        /** 主动脚掌采到前后缘内侧。固定在小腿上的盒可能覆盖整段腿，采样半径限为 0.1 m。 */
        float footprintReach(boolean fullBox) {
            if (radius > 0f) return 0.8f * radius;
            if (points.length <= 1) return 0f;
            float minZ = Float.POSITIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
            for (var v : points) {
                minZ = Math.min(minZ, v.z);
                maxZ = Math.max(maxZ, v.z);
            }
            float reach = 0.4f * (maxZ - minZ);
            return fullBox ? reach : Math.min(0.10f, reach);
        }
    }

    private record Support(Node node, int modes, SupportShape shape, HitBox hitBox, float frictionScale) {
        SupportShape heightShape(LocomotionMode mode) {
            // WALK 的根标高、标定和 IK 使用同一接触几何。碰撞与诊断保留原形状。
            return mode == LocomotionMode.WALK && node.walkShape != null ? node.walkShape : shape;
        }
    }

    /**
     * 物理线程按需采集。基础、目标、解算和物理末端均为世界坐标，轮足使用轮心。
     * @param grounded 足端目标贴合有效踏面，包含接触两端的过渡
     * @param locked 世界锚点完全生效且未因可达性或踏面退让，物理端仍有跟随误差
     */
    public record FootSample(String name, float weight, float jointWeight,
                             IKStatus status,
                             float baseY, float targetY,
                             float solvedX, float solvedY, float solvedZ,
                             float physicalX, float physicalY, float physicalZ,
                             boolean wheel, int prefix, int groups, float linearError, float angularError, float tangentError,
                             float physicalBottom, float solvedBottom,
                             float radius, boolean grounded, boolean locked) {}

    public List<FootSample> footSamples() {
        return feet.stream().map(foot -> foot.ik.sample()).toList();
    }

    private record Foot(Node legRoot, Support support, LegIk ik) {}
    private record FrameGaitData(Map<String, WalkCycle> cycles, WalkCycleLoader.IdleStand idleStand, float speedLimit) {
        static final FrameGaitData EMPTY = new FrameGaitData(Map.of(), WalkCycleLoader.IdleStand.EMPTY, 0f);
    }
    // 按部件安装顺序绑定各模式的末端。只有 WALK 表参与轨道、网络相位和步态调度。
    private final List<Foot> walkFeet = new ArrayList<>();
    private final List<Foot> driveFeet = new ArrayList<>();
    private final List<Foot> slideFeet = new ArrayList<>();
    private List<Foot> feet = walkFeet;
    private final FootGaitCoordinator footGait = new FootGaitCoordinator();
    private final Vec3d pivotOffsetFromRoot = new Vec3d();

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
    /**
     * 装配绑定时按步行相位的安装序冻结声源。
     * @param sole 步行支撑末端，客户端主线程只读取呈现位姿
     * @param sounds 所属腿变体的足音配置
     */
    public record WalkSoundSource(SubPart sole, LocomotionAttr.WalkSounds sounds) {}
    // 同一素体共享曲线和接触事件，成员 UUID、轨道归属与脚掌声源只在本装配有效。
    private record WalkBinding(FrameGaitData gait, Map<UUID, Map<String, Integer>> groups, List<String> hips,
                               List<WalkSoundSource> sources) {
        static final WalkBinding EMPTY = new WalkBinding(FrameGaitData.EMPTY, Map.of(), List.of(), List.of());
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

    /**
     * 客户端主线程从当前装配快照定位声音，服务端物理线程按相同下标筛选发声腿。
     * @param index 步行末端安装序号，从零起算
     * @return 下标越界或装配未就绪时返回空
     */
    public @Nullable WalkSoundSource walkSoundSource(int index) {
        var sources = walkBinding.sources;
        return index >= 0 && index < sources.size() ? sources.get(index) : null;
    }

    /**
     * 装配创建时由主线程绑定，在场重绑由物理线程执行。
     * @param data 当前素体的共享步态数据
     * @return 同序的骨骼轨道、髋部名称与声源，缺少步行足端时为空绑定
     */
    private WalkBinding bindWalkTracks(FrameGaitData data) {
        if (root == null || walkFeet.isEmpty()) return WalkBinding.EMPTY;
        var groups = new HashMap<UUID, Map<String, Integer>>();
        var parent = new HashMap<String, String>();
        var hips = new HashMap<Integer, String>();
        var sources = new ArrayList<WalkSoundSource>(walkFeet.size());
        var model = root.subPart.part.modelController.getModel().getOrigin();
        for (var bone : model.getBones().values()) parent.put(bone.getName(), bone.getParentName());
        for (int i = 0; i < walkFeet.size(); i++) {
            var foot = walkFeet.get(i);
            var locator = model.getLocators().get(foot.ik.hipName());
            if (locator != null) hips.put(i, locator.getBone().getName());
            var sole = foot.support.node.subPart;
            var leg = (BodyPart) sole.part;
            var walk = leg.type.locomotion(leg.variantName).walk().orElseThrow();
            sources.add(new WalkSoundSource(sole, walk.sounds()));
            if (leg == root.subPart.part) continue;
            // 同一腿部件上的踝、收起的轮子和附属装甲都跟随这条腿的步行时钟。
            var indices = new HashMap<String, Integer>();
            for (var name : leg.getBones().keySet()) indices.put(name, i);
            groups.put(leg.uuid, Map.copyOf(indices));
        }
        groups.put(root.subPart.part.uuid, WalkCycleLoader.exclusiveBranches(parent, hips));
        return new WalkBinding(data, Map.copyOf(groups), walkFeet.stream().map(foot -> foot.ik.hipName()).toList(),
                List.copyOf(sources));
    }

    /**
     * 物理线程在蹬地释放足印前选一个参与本次承重的声源。双脚落地录音只播放一次。
     * @param support 整机已确认的支撑面
     * @param speed 接触前的法向接近速度（m/s）
     * @param heavySpeed 重落地阈值（m/s）
     * @return 带足端索引的落地动作，无匹配项时保留无声着地
     */
    MotionEvent landing(WalkSupport support, float speed, float heavySpeed) {
        var kind = AirborneTracker.impactKind(speed, heavySpeed);
        if (kind == null) return MotionEvent.LAND;
        for (int i = 0; i < walkFeet.size(); i++) {
            var foot = walkFeet.get(i);
            var sole = foot.ik.sole;
            if (sole.deck != support.deck || (!sole.fixed && !Float.isFinite(sole.tread))
                    || !foot.support.node.powered || !foot.support.hitBox.isActive()) continue;
            var source = walkSoundSource(i);
            if (source != null && source.sounds.sound(kind).isPresent()) return new MotionEvent(kind, i);
        }
        return MotionEvent.LAND;
    }

    /**
     * 物理线程在步态推进后采集本步落脚。只计已完成的摆动，忽略静立时不足腿长 5% 的微调。
     * @return 依安装序排列的落脚动作，无声步不分配列表
     */
    List<MotionEvent> stepSounds() {
        List<MotionEvent> steps = null;
        for (int i = 0; i < walkFeet.size(); i++) {
            var st = footGait.state(i);
            if (st.contact == 0) continue;
            var source = walkSoundSource(i);
            if (source == null || source.sounds.step().isEmpty()) continue;
            if (!st.travel && Math.hypot(st.targetX - st.startX, st.targetZ - st.startZ)
                    < .05 * walkInputs.get(i).chainLength) continue;
            if (steps == null) steps = new ArrayList<>();
            steps.add(new MotionEvent(MotionEvent.Kind.STEP, i));
        }
        return steps == null ? List.of() : List.copyOf(steps);
    }

    /**
     * 仅在服务端录制时调用。物理步开始时的髋、IK 前足端和 IK 后足端都是世界坐标（m）。
     * 比较积分后的实足与髋时，取下一物理步的髋，跳过传送和装配切换边界。
     */
    public void appendWalkForecast(StringBuilder out, List<FootSample> samples) {
        if (feet != walkFeet) return;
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
            if (st.mode == FootGaitCoordinator.Mode.PLANTED) {
                var support = st.support;
                out.append("|walk_lock_").append(in.hip).append('=').append(support.weight).append('/')
                        .append(support.limited ? 1 : 0).append('/').append(support.anchorX).append('/')
                        .append(support.anchorZ).append('/').append(st.targetX).append('/').append(st.targetZ);
            }
            out.append("|walk_pose_").append(in.hip).append('=')
                    .append(in.hipX).append('/').append(in.hipY).append('/').append(in.hipZ).append('/')
                    .append(in.animX).append('/').append(in.animY).append('/').append(in.animZ).append('/')
                    .append(sample.solvedX()).append('/').append(sample.solvedY()).append('/').append(sample.solvedZ());
        }
    }

    /** 按加载期 {@code idle} 静立脚底高度计算的目标站高偏移（m），未采样时返回 NaN。 */
    float idleSupportOffsetY(float halfHeight) {
        float low = walkBinding.gait.idleStand().lowestSoleY();
        return Float.isFinite(low) ? -halfHeight - low : Float.NaN;
    }

    /** 装配加载完成时调用，已入场的身体仅在物理线程重载。一次发布整份结果。 */
    public void loadWalkCycles(@Nullable ArmsFrame template) {
        try {
            // 客户端利用未入场的关节绑定足端和动画轨道，步态采样由服务端负责。
            if (root != null && root.subPart.part.getLevel().isClientSide()) {
                walkBinding = bindWalkTracks(FrameGaitData.EMPTY);
                return;
            }
            var data = template == null ? buildGaitData()
                    : FRAME_GAIT_DATA.computeIfAbsent(template, ignored -> buildGaitData());
            var binding = bindWalkTracks(data);
            clearGait();
            for (var foot : walkFeet) {
                var rest = data.idleStand().restOffsets().get(foot.ik.hipName());
                if (rest != null) foot.ik.setRestOffset(rest.x, rest.y, rest.z);
                else foot.ik.setRestOffset(Float.NaN, Float.NaN);
            }
            walkBinding = binding;
        } catch (RuntimeException error) {
            clearGait();
            for (var foot : walkFeet) foot.ik.setRestOffset(Float.NaN, Float.NaN);
            walkBinding = WalkBinding.EMPTY;
            ARMS.LOGGER.warn("无法绑定步态分析所需的腿部关节", error);
        }
    }

    private FrameGaitData buildGaitData() {
        if (root == null || walkFeet.isEmpty()) return FrameGaitData.EMPTY;
        var legs = new ArrayList<WalkCycleLoader.Leg>();
        for (var foot : walkFeet) {
            var chain = foot.ik.bindChain(false);
            if (chain == null) continue;
            var shapes = List.of(foot.ik.supportShape());
            legs.add(new WalkCycleLoader.Leg(foot.ik, chain, foot.support.node.subPart, shapes));
        }
        if (legs.isEmpty()) return FrameGaitData.EMPTY;
        var cycles = WalkCycleLoader.load(root.subPart, legs);
        // 方向切换和降档不应骤然降低整机的迈步上限。滑行期间也能从装配读取同一判据。
        float limit = 0f;
        for (var cycle : cycles.values()) limit = Math.max(limit, cycle.speedLimit());
        return new FrameGaitData(cycles, WalkCycleLoader.sampleIdleStand(root.subPart, legs), limit);
    }

    /** 一个部件在每个模式只提供一份动力。未指定支撑几何的部件只要求根有供能。 */
    private record GroundLeg(Node root, @Nullable LegDriveAttr attr, List<Support> supports,
                            LocomotionAttr.PushOff pushOff, @Nullable WalkSole sole) {
        boolean powered() {
            return powered(false);
        }

        boolean powered(boolean requireActive) {
            if (!root.powered) return false;
            for (int i = 0; i < supports.size(); i++) {
                var support = supports.get(i);
                if (support.node.powered && (!requireActive || support.hitBox.isActive())) return true;
            }
            return supports.isEmpty();
        }

        boolean bearsLoad(WalkSupport walk) {
            // 轮履和没有独立采样的足端共用中央支撑。步行只计入当前支撑面上的有效足印。
            return sole == null || !walk.enabled()
                    || sole.deck == walk.deck && (sole.fixed || Float.isFinite(sole.tread));
        }
    }

    private final List<GroundLeg> walkLegs = new ArrayList<>();
    private final List<GroundLeg> wheelLegs = new ArrayList<>();
    private final List<GroundLeg> slideLegs = new ArrayList<>();
    private final Quaternion surfaceRotation = new Quaternion();
    private final Vector3f localSlip = new Vector3f();
    private final List<WheelDrive.Leg> poweredLegs = new ArrayList<>();
    private double wheelFront, wheelSide, wheelRolling;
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
    private final List<LegDriveAttr> drives = new ArrayList<>();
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
    private int walkGaits;
    private int driveGaits;

    /** 宿主在成员和接线就绪后绑定。只展开参考根所在分量，保留运动能力声明以判断无腿状态。 */
    public void bind(SubPart reference, AssemblyTopology<?> topology, List<LegDriveAttr> legacyLegs) {
        graph = topology.joints();
        var tree = graph.rootedAt(reference);
        cyclic = !tree.extraEdges().isEmpty();
        members.clear();
        hasGravityDrivers = false;
        supports.clear();
        walkLegs.clear();
        wheelLegs.clear();
        slideLegs.clear();
        slideFeet.clear();
        walkFeet.clear();
        driveFeet.clear();
        feet = walkFeet;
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
            // 一旦装过驱动件，拆空时也不能恢复兼容步行出力。
            declared |= attr.hasDrive();
            var soles = new ArrayList<Support>();
            var wheels = new ArrayList<Support>();
            var skids = new ArrayList<Support>();
            attr.supports().forEach((name, support) -> {
                int mask = 0;
                if (attr.walk().isPresent() && attr.walk().get().supports().contains(name)) mask |= LocomotionMode.WALK.bit();
                if (attr.drive().isPresent() && attr.drive().get().supports().contains(name)) mask |= LocomotionMode.DRIVE.bit();
                if (attr.slide().isPresent() && attr.slide().get().supports().contains(name)) mask |= LocomotionMode.SLIDE.bit();
                if (attr.skim().isPresent() && attr.skim().get().supports().contains(name)) mask |= LocomotionMode.SKIM.bit();
                if (mask != 0) bindSupport(body, support, mask, soles, wheels, skids);
            });
            var legRoot = members.get(body.rootSubPart);
            if (legRoot == null) continue;
            var walk = attr.walk().orElse(null);
            var drive = attr.drive().orElse(null);
            var foot = bindFoot(tree, legRoot, soles);
            if (walk != null && (walk.supports().isEmpty() || !soles.isEmpty())) {
                walkLegs.add(new GroundLeg(legRoot, walk.leg(), soles, attr.pushOff(), foot == null ? null : foot.ik.sole));
            }
            if (drive != null && (drive.supports().isEmpty() || !wheels.isEmpty())) {
                wheelLegs.add(new GroundLeg(legRoot, drive.leg(), wheels, attr.pushOff(), null));
            }
            var wheel = wheels.equals(soles) ? foot : bindFoot(tree, legRoot, wheels);
            if (foot != null) {
                walkFeet.add(foot);
                foot.support.node.walkShape = foot.ik.supportShape();
            }
            if (wheel != null) driveFeet.add(wheel);
            if (!skids.isEmpty()) {
                slideLegs.add(new GroundLeg(legRoot, null, skids, attr.pushOff(), null));
                var skid = skids.equals(soles) ? foot : skids.equals(wheels) ? wheel : bindFoot(tree, legRoot, skids);
                if (skid != null) slideFeet.add(skid);
            }
        }
        fallback = declared ? List.of() : List.copyOf(legacyLegs);
        if (!reference.part.getLevel().isClientSide()) refresh();
    }

    /**
     * 装配独占加载期绑定支撑形状与摩擦倍率，同一命中框可供不同模式按各自的支撑点使用。
     * @param body 支撑点所属的身体部件
     * @param support 部件变体内的支撑声明
     * @param mask 引用该支撑的运动模式位集
     * @param soles 本腿的步行支撑输出
     * @param wheels 本腿的行驶轮面输出
     * @param skids 本腿的滑行支撑输出
     */
    private void bindSupport(BodyPart body, LocomotionAttr.Support support, int mask,
                             List<Support> soles, List<Support> wheels, List<Support> skids) {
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
            if (wheel) {
                var axis = part.attr.wheelAxes.get(id);
                if (axis == null) ARMS.LOGGER.warn("轮足 {} 缺少几何轴 {}，仅控制轮心", name, id);
                geometry = new SupportShape(geometry.points(), geometry.radius(), axis,
                        2f * part.attr.wheelHalfWidths.getOrDefault(id, 0f));
            }
            var bound = new Support(node, mask, geometry, part.getHitBox(id), support.frictionScale());
            supports.add(bound);
            if (LocomotionMode.WALK.availableIn(mask)) soles.add(bound);
            if (wheel && LocomotionMode.DRIVE.availableIn(mask)) wheels.add(bound);
            if (LocomotionMode.SLIDE.availableIn(mask)) skids.add(bound);
        }
        if (before == supports.size()) throw new IllegalArgumentException("找不到支撑形状 " + name);
    }

    /** 每个模式独立选择一个落点。同一命中箱的多个盒共用最低盒的底面中心，滚轮取轮心。 */
    private @Nullable Foot bindFoot(JointGraph.Tree tree, Node legRoot, List<Support> contacts) {
        if (contacts.isEmpty()) return null;
        var lowest = contacts.getFirst();
        for (var contact : contacts) {
            if (contact.hitBox != lowest.hitBox || contact.node != lowest.node) {
                ARMS.LOGGER.warn("同一腿有多个独立支撑位置 {} 和 {}，跳过足端绑定", lowest.hitBox, contact.hitBox);
                return null;
            }
        }
        // 由装配路径确定驱动髋。两端都可核实挂点方向，实际关节及驱动状态由服务端绑定 IK 时验证。
        var end = lowest.node.subPart;
        var path = tree.uniquePath(end);
        if (path.isEmpty() || path.getFirst().part != legRoot.subPart) return null;
        for (var link : path) {
            if (!link.fromA() || link.incoming.drive() == null || link.part.part != end.part) return null;
        }
        var hip = path.getFirst().incoming.drive();
        var ik = end.part.assembly.getSubsystemController().ik();
        var tip = new org.joml.Vector3f();
        var chain = ik.bindAnimation(hip, end, tip);
        if (chain == null) return null;
        initialPose.identity();
        chain.composeAnimation(initialPose, (part, bone) -> null);
        for (var contact : contacts) {
            if (contact.shape.lowestY(initialPose) < lowest.shape.lowestY(initialPose)) lowest = contact;
        }
        int rotations = 0;
        for (int i = 0; i < path.size(); i++) if (chain.canRotate(i)) rotations++;
        boolean independent = rotations >= 3 && chain.canRotate(path.size() - 1);
        var shape = independent ? lowest.shape : lowest.shape.inscribedBall(initialPose);
        var points = shape.points;
        for (var point : points) tip.add(point.x, point.y, point.z);
        tip.div(points.length);
        if (points.length > 1) {
            // 脚掌局部支点固定在底面中心，最低角点可随姿态切换。
            var face = shape.inscribedBall(initialPose);
            var center = face.points[0];
            var up = initialPose.getUnnormalizedRotation(new org.joml.Quaternionf());
            LegIk.levelSole(up, shape);
            up.transformInverse(tip.set(0, -face.radius, 0)).add(center.x, center.y, center.z);
        }
        return new Foot(legRoot, lowest, new LegIk(hip, end, tip, shape, lowest.shape));
    }

    boolean hasFeet() { return !walkFeet.isEmpty() || !driveFeet.isEmpty() || !slideFeet.isEmpty(); }

    /** 物理线程先查脚下几何。即使处于空中且本步完全不请求 IK，也可以捕获踏面。 */
    void probeWalk(WalkSupport support) {
        for (int i = 0; i < walkFeet.size(); i++) {
            var foot = walkFeet.get(i);
            var node = foot.support.node;
            if (!node.connected || !foot.support.hitBox.isActive()) {
                foot.ik.sole.clear();
                continue;
            }
            foot.ik.probe(support, node.powered, -walkBinding.gait.idleStand().lowestSoleY());
        }
        support.finishProbes();
    }

    WalkTrajectory walkTrajectory() { return footGait.plan.trajectory(); }

    /** @return 物理线程读取的整机步态速度上限（m/s），零表示没有可用的原片标定 */
    float walkSpeedLimit() { return walkBinding.gait.speedLimit(); }

    /**
     * 物理线程在探地前决定步行足端能否随身体滑动。
     *
     * @param gait 本步逻辑步态
     * @param overspeed 速度是否超出步行能力
     * @return 超速滑行或没有待收步的滑行期间为真
     */
    boolean driftWithoutSteps(Gait gait, boolean overspeed) {
        return gait == Gait.DRIFT && (overspeed || !footGait.hasStepsToSettle());
    }

    void prepareFeet(LegIk.Frame frame, boolean enabled) {
        stepFootprints = List.of();
        boolean stepping = enabled && frame.mode == LocomotionMode.WALK && (frame.plant || frame.walking);
        if (!stepping) clearGait();
        var selected = switch (frame.mode) {
            case DRIVE -> driveFeet;
            case SLIDE -> slideFeet;
            default -> walkFeet;
        };
        if (feet != selected) {
            // 同一髋下只能有一个任务。切换时释放上一末端的接触和历史，再请求本步姿态。
            for (var foot : feet) {
                foot.ik.requestPose(frame, false);
                foot.support.node.foot = null;
            }
            feet = selected;
        }
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            var support = foot.support;
            support.node.foot = foot.ik;
            boolean available = enabled && frame.mode.availableIn(support.modes)
                    && support.node.powered && support.hitBox.isActive();
            foot.ik.requestPose(frame, available);
        }
        if (!stepping) {
            if (frame.presenter != null) frame.presenter.releaseWalk();
            return;
        }
        while (walkInputs.size() < feet.size()) walkInputs.add(new FootGaitCoordinator.FootInput());
        if (walkInputs.size() > feet.size()) walkInputs.subList(feet.size(), walkInputs.size()).clear();
        boolean requested = false;
        for (int i = 0; i < feet.size(); i++) {
            var foot = feet.get(i);
            var input = walkInputs.get(i);
            foot.ik.prepareStepInput(input);
            input.massFraction = motion.mass() > 0 ? foot.legRoot.branchMass / motion.mass() : 0;
            input.gravity = motion.verticalGravity();
            requested |= input.available;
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
        if (plan.turnAhead(frame.dt) != 0f) {
            motion.centerOffset(frame.root, pivotOffsetFromRoot);
            plan.pivotOffset(pivotOffsetFromRoot.x, pivotOffsetFromRoot.z);
        }
        footGait.prepare(walkInputs, frame.dt);
        if (frame.support != null) frame.support.forecast(plan);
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
            if (frame.driftWithoutSteps) {
                footGait.followTerrain(walkInputs);
                stepFootprints = List.of();
            } else {
                footGait.advance(walkInputs, frame.dt, frame.ground);
                stepFootprints = null;
            }
            if (footprintRequested) {
                footprints = debugWalkFootprints();
                footprintRequested = false;
            }
            for (int i = 0; i < feet.size(); i++) {
                var ik = feet.get(i).ik;
                var state = footGait.state(i);
                ik.applyWalkState(rig, state);
                if (frame.support != null) frame.support.constrain(ik.sole, footGait.plan, walkInputs.get(i), state);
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
        walkGaits = driveGaits = 0;
        legs.clear();
        drives.clear();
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
            node.branchMass = node.connected ? motion.add(node.subPart.body, node.gravity.weight) : 0;
            if (!node.powered) continue;
            var child = node.subPart;
            if (child.part instanceof BodyPart body && child == body.rootSubPart) {
                var attr = body.type.locomotion(body.variantName);
                modes |= attr.mask();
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
        // 复用已连通的负载树。自由轮和挂件也随腿运动，不依赖骨骼名、链长或关节数量。
        if (!walkFeet.isEmpty()) {
            for (int i = loadCount - 1; i > 0; i--) {
                var node = loadOrder[i];
                if (node.connected) node.parent.branchMass += node.branchMass;
            }
        }
        // 所有下游节点的供能状态就绪后再筛腿。接地、悬挂行程与收放动画都不改变可选档位。
        for (var leg : walkLegs) if (leg.powered()) legs.add(leg.attr);
        for (var leg : wheelLegs) if (leg.powered()) drives.add(leg.attr);
        if (!fallback.isEmpty()) {
            modes = LocomotionMode.WALK.bit();
            legs.addAll(fallback);
        }
        walkGaits = commonGaits(legs);
        driveGaits = commonGaits(drives);
        if (LocomotionMode.SLIDE.availableIn(modes)) {
            modes &= ~LocomotionMode.SLIDE.bit();
            for (var leg : slideLegs) {
                if (leg.powered()) {
                    modes |= LocomotionMode.SLIDE.bit();
                    break;
                }
            }
        }
        if (walkGaits == 0) modes &= ~LocomotionMode.WALK.bit();
        if (driveGaits == 0) modes &= ~LocomotionMode.DRIVE.bit();
        return modes;
    }

    /** 在模式交接前读取最近一次承重样本。宽限期只允许当时承重且当前有动力的腿起跳。 */
    void collectPushOff(LocomotionMode mode, boolean supported, WalkSupport walk, LegPushOff out) {
        out.clear();
        List<GroundLeg> sources = switch (mode) {
            case WALK -> walkLegs;
            case DRIVE -> wheelLegs;
            case SLIDE -> slideLegs;
            default -> List.of();
        };
        for (int i = 0; i < sources.size(); i++) {
            var leg = sources.get(i);
            if (leg.pushOff.equals(LocomotionAttr.PushOff.NONE)) continue;
            if (supported) leg.root.pushOffContact = leg.bearsLoad(walk);
            if (leg.root.pushOffContact && leg.powered(true)) out.add(leg.pushOff);
        }
    }

    /**
     * 物理线程按承重腿平分法向载荷，每个命中框按支撑点倍率缩放后取腿内均值。一个命中框的多个形状只采一次。
     * @param mode 步行或滑行
     * @param walk 步行足印，使用中央支撑时由整机判定接地
     * @param x 世界水平作用方向 X 分量，允许未归一化
     * @param z 世界水平作用方向 Z 分量，允许未归一化
     * @return 足端侧摩擦系数。未声明支撑几何时返回 NaN，已声明但无有效接触时返回零
     */
    float footFriction(LocomotionMode mode, WalkSupport walk, float x, float z) {
        var legs = mode == LocomotionMode.SLIDE ? slideLegs : walkLegs;
        double sum = 0;
        int count = 0;
        boolean declared = false;
        for (int i = 0; i < legs.size(); i++) {
            var leg = legs.get(i);
            if (leg.supports.isEmpty()) continue;
            declared = true;
            if (!leg.root.powered || !leg.bearsLoad(walk)) continue;
            double materials = 0;
            int boxes = 0;
            HitBox previous = null;
            for (int j = 0; j < leg.supports.size(); j++) {
                var support = leg.supports.get(j);
                var box = support.hitBox;
                if (box == previous || !support.node.powered || !box.isActive()) continue;
                previous = box;
                var mu = box.attr.friction();
                if (mu.x() == mu.y() && mu.y() == mu.z()) {
                    materials += support.frictionScale * coefficient(mu.x());
                } else {
                    support.node.subPart.body.getPhysicsRotation(surfaceRotation);
                    MyQuaternion.rotateInverse(surfaceRotation, localSlip.set(x, 0f, z), localSlip);
                    materials += support.frictionScale * directionalFriction(localSlip, mu.x(), mu.y(), mu.z());
                }
                boxes++;
            }
            if (boxes > 0) {
                sum += materials / boxes;
                count++;
            }
        }
        return count > 0 ? (float) (sum / count) : declared ? 0f : Float.NaN;
    }

    /** 物理线程将局部各向异性缩放投影回作用方向，静止时取局部水平两轴均值。 */
    static double directionalFriction(Vector3f local, double x, double y, double z) {
        double length2 = local.lengthSquared();
        if (length2 == 0) return (coefficient(x) + coefficient(z)) * 0.5;
        return (local.x * local.x * coefficient(x) + local.y * local.y * coefficient(y)
                + local.z * local.z * coefficient(z)) / length2;
    }

    /** 物理线程过滤外部材质中的无效摩擦系数。 */
    private static double coefficient(double value) {
        return Double.isFinite(value) ? Math.max(0, value) : 0;
    }

    /** 纯制动部件不参与选档。没有推进源或各推进源没有共同档位时禁止主动移动。 */
    static int commonGaits(List<LegDriveAttr> sources) {
        int common = Gait.ALL_GEARS;
        boolean powered = false;
        for (var source : sources) {
            if (source.maxForce() == 0f) continue;
            common &= source.gaitMask();
            powered = true;
        }
        return powered ? common : 0;
    }

    /**
     * 物理线程在表现层启动时读取已装配步行驱动的共同档位。两端都按安装配置选片，临时失能只影响出力。
     *
     * @return 各驱动腿声明的档位交集，无步行驱动时为零
     */
    public int declaredWalkGaits() {
        return commonGaits(walkLegs.isEmpty() ? fallback : walkLegs.stream().map(GroundLeg::attr).toList());
    }

    /** 物理线程取整机档位。滑行与悬浮的动作选择独立于腿部力速曲线。 */
    public int gaitMask(LocomotionMode mode) {
        return switch (mode) {
            case WALK -> walkGaits;
            case DRIVE -> driveGaits;
            case SLIDE, SKIM, HOVER, FLIGHT -> Gait.ALL_GEARS;
        };
    }

    /**
     * 物理线程按有效动力路径和轮胎几何筛选轮组，牵引力臂取实际刚体位置。
     * 支撑点倍率同时缩放纵向和侧向附着，滚阻独立计算。整机的接地许可由控制器判定。
     * @param com 连通装配质心（m）
     * @param forward 机体水平单位前轴
     * @return 本步有效的轮足列表，下次采样时复用
     */
    List<WheelDrive.Leg> poweredWheels(Vector3f com, Vector3f forward) {
        poweredLegs.clear();
        wheelFront = wheelSide = wheelRolling = 0;
        for (var leg : wheelLegs) {
            if (!leg.root.powered || leg.root.subPart.isDestroyed()) continue;
            double arm = 0, frontMu = 0, sideMu = 0, rolling = 0;
            int count = 0;
            for (var wheel : leg.supports) {
                var part = wheel.node.subPart;
                if (!wheel.node.powered || part.isDestroyed() || !wheel.hitBox.isActive()) continue;
                frontMu += wheel.frictionScale * coefficient(wheel.hitBox.getMuFront());
                sideMu += wheel.frictionScale * coefficient(wheel.hitBox.getMuSide());
                // 材质给的是无量纲滚阻系数，控制器直接用法向载荷换算水平阻力。
                rolling += coefficient(wheel.hitBox.attr.rollingFriction());
                part.body.getTransform(wheelPose);
                MyQuaternion.rotate(wheelPose.getRotation(), wheel.shape.points[0], wheelCenter)
                        .addLocal(wheelPose.getTranslation());
                arm += (wheelCenter.x - com.x) * forward.z - (wheelCenter.z - com.z) * forward.x;
                count++;
            }
            if (count > 0) {
                poweredLegs.add(new WheelDrive.Leg(leg.attr, arm / count));
                wheelFront += frontMu / count;
                wheelSide += sideMu / count;
                wheelRolling += rolling / count;
            }
        }
        return poweredLegs;
    }

    /**
     * 物理线程按本步有效轮组均分载荷，使用与牵引力臂相同的接地样本。
     * @param surface 承载面摩擦系数
     * @param rolling 承载面滚阻倍率
     * @return 轮组的组合摩擦，无接触时三项均为零
     */
    WheelDrive.Grip wheelGrip(float surface, float rolling) {
        double share = poweredLegs.isEmpty() ? 0 : 1.0 / poweredLegs.size();
        double weight = coefficient(surface) * share;
        return new WheelDrive.Grip(Math.min(10, wheelFront * weight), Math.min(10, wheelSide * weight),
                Math.min(10, wheelRolling * coefficient(rolling) * share));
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

    /** 喷口与腿部共用根节点至安装子零件的有效动力路径。 */
    boolean powered(SubPart host) {
        var node = members.get(host);
        return node != null && node.powered;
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
            if (pose != null) lowest = Math.min(lowest, support.heightShape(mode).lowestY(pose));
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
            lowest = Math.min(lowest, support.heightShape(mode).lowestY(initialPose));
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
