package io.github.sweetzonzi.arms_core.common.part;

import cn.solarmoon.spark_core.util.SparkMathKt;
import com.jme3.math.Transform;
import com.jme3.math.Vector3f;
import com.mojang.datafixers.util.Pair;
import io.github.sweetzonzi.arms_core.common.mech.subsystem.MechaControllerSubsystem;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.PartDefinitions;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.PartRestoreMode;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartType;
import io.github.sweetzonzi.machine_max.common.mech.part.SubPart;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.AbstractConnector;
import io.github.sweetzonzi.machine_max.common.mech.part.connector.SimpleConnector;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import jme3utilities.math.MyMath;
import net.minecraft.world.level.Level;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 入世前准备完整身体。负责新建布局和恢复参考系，装配归属由 ArmsCore 设置。 */
public record ArmsBodyAssembly(BodyPart core, List<AbstractPart<?>> parts, List<Link> links, String name) {
    private static final Comparator<ArmsFrame.Endpoint> ENDPOINT_ORDER = Comparator
            .comparing(ArmsFrame.Endpoint::member).thenComparing(ArmsFrame.Endpoint::subPart)
            .thenComparing(ArmsFrame.Endpoint::connector);

    /** 跨部件连接及其安装参考系。双端创建同构的关节对象，只有服务端把约束加入物理世界。 */
    public record Link(AbstractConnector advanced, SimpleConnector simple, Transform frameA, Transform frameS) {
        public ConnectionData save() {
            return new ConnectionData(advanced.subPart.part.uuid, advanced.subPart.name, advanced.name,
                    new PosRot(frameA.clone()), simple.subPart.part.uuid, simple.subPart.name,
                    simple.name, new PosRot(frameS.clone()));
        }

        /** 主线程按安装参考系构造关节。客户端仅用它解析动画链。 */
        private void attach() {
            advanced.actualTransform = frameA.clone();
            simple.actualTransform = frameS.clone();
            if (!advanced.attach(simple)) throw new IllegalArgumentException("无法建立身体连接：" + save());
        }

        /** 主线程解开未入场的外部关节，释放两端刚体对关节的引用，供核心复用挂点。 */
        private void detachUnpublished() {
            if (advanced.attachedConnector != simple) return;
            var joint = advanced.joint;
            advanced.detach(true);
            if (joint != null) joint.destroy();
        }

        /** 快照复用现有核心时，将边的核心端重新指向正式实例。 */
        public Link withCore(BodyPart core) {
            return new Link(remap(advanced, core), (SimpleConnector) remap(simple, core), frameA, frameS);
        }

        private static AbstractConnector remap(AbstractConnector endpoint, BodyPart core) {
            return endpoint.subPart.part.uuid.equals(core.uuid)
                    ? core.subParts.get(endpoint.subPart.name).connectors.get(endpoint.name) : endpoint;
        }
    }

    /** 从定义分配成员，生成树只负责布放，随后用整张图建立关节。 */
    public static ArmsBodyAssembly create(Level level, ArmsFrame frame, Transform rootPose) {
        var definitions = PartDefinitions.all(level.isClientSide());
        frame.validateDefinitions(definitions);
        Map<String, AbstractPart<?>> members = new LinkedHashMap<>();
        try {
            for (var entry : frame.parts().entrySet()) {
                var member = entry.getValue();
                var part = PartFactory.create(definitions.get(member.part()), member.variant(), level, BodyPart.CONTEXT);
                members.put(entry.getKey(), part);
                validateInternalStructure(part);
            }
            var core = (BodyPart) members.get(frame.core());
            // 在原点附近闭合挂点，避免远离世界原点时单精度坐标吞掉误差。
            // 目标位姿定义在运动参考根 C 上；先求公共变换把 C 对齐到原点目标旋转，再整件移动核心。
            var reference = MechaControllerSubsystem.requireUnique(core).getSubPart();
            var target = new Transform(Vector3f.ZERO, rootPose.getRotation().clone());
            var delta = MyMath.combine(reference.body.getTransform(null).invert(), target, new Transform());
            core.setTransform(MyMath.combine(core.rootSubPart.body.getTransform(null), delta, new Transform()));
            var links = layout(frame, members);
            for (var part : members.values()) {
                var pose = part.rootSubPart.body.getTransform(null);
                pose.setTranslation(pose.getTranslation().add(rootPose.getTranslation()));
                part.setTransform(pose);
            }
            links.forEach(Link::attach);
            return new ArmsBodyAssembly(core, List.copyOf(members.values()), links, "ArmsCore");
        } catch (RuntimeException | Error failure) {
            members.values().forEach(AbstractPart::discardUnattached);
            throw failure;
        }
    }

    /**
     * 主线程验证身体结构，按保存的参考系恢复外部连接。
     * @param level 装配所属维度
     * @param data 身体的完整组成快照
     * @param attachJoints 新建双端实例时直接构造关节。复用核心时待挂点重映射后统一构造
     * @return 尚未入场的成员与外部边，结构不合法时释放临时成员并抛出异常
     */
    public static ArmsBodyAssembly restore(Level level, ArmsBodyData data, boolean attachJoints) {
        data.validate().getOrThrow();
        for (var saved : data.parts()) {
            var type = PartFactory.validateRestore(saved, level.isClientSide());
            if (!(type instanceof BodyPartType || type instanceof RegularPartType)
                    || !type.getVariant(saved.variant).subParts.keySet().equals(saved.subParts.keySet())) {
                throw new IllegalArgumentException("身体定义无效或保存结构不完整：" + saved.registryKey);
            }
        }
        Map<UUID, AbstractPart<?>> members = new LinkedHashMap<>();
        try {
            for (var saved : data.parts()) {
                var part = PartFactory.restore(saved, level, PartRestoreMode.FULL_STATE, BodyPart.CONTEXT);
                members.put(part.uuid, part);
                validateInternalStructure(part);
            }
            var core = (BodyPart) members.get(data.corePartId());
            var links = new ArrayList<Link>();
            for (var saved : data.connections()) {
                var a = resolve(members.get(saved.partUuidA), saved.subPartNameA, saved.advConnectorName);
                var b = resolve(members.get(saved.partUuidS), saved.subPartNameS, saved.simpleConnectorName);
                if (!(b instanceof SimpleConnector simple)) {
                    throw new IllegalArgumentException("保存连接的对接端必须是简单连接点：" + saved);
                }
                links.add(new Link(a, simple, saved.posRotA.toTransform(), saved.posRotS.toTransform()));
            }
            if (attachJoints) links.forEach(Link::attach);
            return new ArmsBodyAssembly(core, List.copyOf(members.values()), List.copyOf(links), data.name());
        } catch (RuntimeException | Error failure) {
            members.values().forEach(AbstractPart::discardUnattached);
            throw failure;
        }
    }

    /**
     * 主线程将快照的外部边接到保留的核心上。镜像关节不参与物理求解，可在换件时直接释放。
     * @param retained 身份保持不变的核心部件
     * @param previous 已发布的外部边，所有关节均在物理空间之外
     * @return 指向实际成员的新连接。安装失败时恢复先前配对并抛出异常
     */
    public List<Link> rebindSnapshot(BodyPart retained, List<Link> previous) {
        var next = links.stream().map(link -> link.withCore(retained)).toList();
        previous.forEach(Link::detachUnpublished);
        try {
            next.forEach(Link::attach);
            return next;
        } catch (RuntimeException | Error failure) {
            next.forEach(Link::detachUnpublished);
            previous.forEach(Link::attach);
            throw failure;
        }
    }

    /** 检查 MM 的内部配对结果，禁止任何孤立子刚体随整件发布。 */
    private static void validateInternalStructure(AbstractPart<?> part) {
        var visited = new HashSet<SubPart>();
        var pending = new ArrayDeque<SubPart>();
        visited.add(part.rootSubPart);
        pending.add(part.rootSubPart);
        while (!pending.isEmpty()) {
            var current = pending.removeFirst();
            for (var connector : current.connectors.values()) {
                if (!connector.internal) continue;
                var other = connector.attachedConnector;
                if (other == null || other.subPart.part != part || connector.joint == null) {
                    throw new IllegalArgumentException("内部连接未配对：" + part.name + "/" + current.name + "/" + connector.name);
                }
                if (visited.add(other.subPart)) pending.addLast(other.subPart);
            }
        }
        if (visited.size() != part.subParts.size()) throw new IllegalArgumentException("子部件未连接到部件根：" + part.name);
    }

    private static List<Link> layout(ArmsFrame frame, Map<String, AbstractPart<?>> members) {
        var edges = frame.connections().stream()
                .map(edge -> ENDPOINT_ORDER.compare(edge.a(), edge.b()) <= 0
                        ? edge : new ArmsFrame.Connection(edge.b(), edge.a()))
                .sorted(Comparator.comparing(ArmsFrame.Connection::a, ENDPOINT_ORDER)
                        .thenComparing(ArmsFrame.Connection::b, ENDPOINT_ORDER)).toList();
        Map<String, List<ArmsFrame.Connection>> incident = new HashMap<>();
        members.keySet().forEach(name -> incident.put(name, new ArrayList<>()));
        Map<ArmsFrame.Connection, Link> links = new HashMap<>();
        for (var edge : edges) {
            incident.get(edge.a().member()).add(edge);
            incident.get(edge.b().member()).add(edge);
            var a = resolve(members.get(edge.a().member()), edge.a().subPart(), edge.a().connector());
            var b = resolve(members.get(edge.b().member()), edge.b().subPart(), edge.b().connector());
            var pair = b instanceof SimpleConnector simple ? Pair.of(a, simple) : Pair.of(b, (SimpleConnector) a);
            links.put(edge, new Link(pair.getFirst(), pair.getSecond(), pair.getFirst().offsetFromMassCenter.clone(),
                    pair.getFirst().calculateExtraTransform(pair.getSecond(), 0f)));
        }

        var placed = new HashSet<String>();
        var pending = new ArrayDeque<String>();
        placed.add(frame.core());
        pending.add(frame.core());
        while (!pending.isEmpty()) {
            String current = pending.removeFirst();
            for (var edge : incident.get(current)) {
                String next = edge.a().member().equals(current) ? edge.b().member() : edge.a().member();
                if (!placed.add(next)) continue;
                placePart(links.get(edge), members.get(next));
                pending.addLast(next);
            }
        }
        // 保留树外边，按成员已就位的姿态检查闭合，保持成员位置与模型枢轴不变。
        for (var edge : edges) {
            var link = links.get(edge);
            var a = worldFrame(link.advanced, link.frameA);
            var b = worldFrame(link.simple, link.frameS);
            if (a.getTranslation().subtract(b.getTranslation()).lengthSquared() > 1e-8f
                    || Math.abs(SparkMathKt.toQuaternionf(a.getRotation()).dot(SparkMathKt.toQuaternionf(b.getRotation())))
                    < 0.999999f) {
                throw new IllegalArgumentException("素体挂点没有闭合：" + edge);
            }
        }
        return edges.stream().map(links::get).toList();
    }

    private static void placePart(Link link, AbstractPart<?> movingPart) {
        boolean movingIsSimple = link.simple.subPart.part == movingPart;
        var moving = movingIsSimple ? link.simple : link.advanced;
        var fixed = movingIsSimple ? worldFrame(link.advanced, link.frameA) : worldFrame(link.simple, link.frameS);
        var movingLocal = movingIsSimple ? link.frameS : link.frameA;
        // 连接点可以在非根 SubPart 上，先求它的目标位姿，再把整件按原相对布局移动。
        var target = MyMath.combine(movingLocal.invert(), fixed, new Transform());
        var rootInMoving = MyMath.combine(movingPart.rootSubPart.body.getTransform(null),
                moving.subPart.body.getTransform(null).invert(), new Transform());
        movingPart.setTransform(MyMath.combine(rootInMoving, target, new Transform()));
    }

    private static Transform worldFrame(AbstractConnector endpoint, Transform local) {
        return MyMath.combine(local, endpoint.subPart.body.getTransform(null), new Transform());
    }

    private static AbstractConnector resolve(AbstractPart<?> part, String subPart, String connector) {
        var child = part.subParts.get(subPart);
        var endpoint = child == null ? null : child.connectors.get(connector);
        if (endpoint == null || endpoint.internal || endpoint.hasPart()) {
            throw new IllegalArgumentException("找不到可用的外部连接点：" + part.name + "/" + subPart + "/" + connector);
        }
        return endpoint;
    }
}
