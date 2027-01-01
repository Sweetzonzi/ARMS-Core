package io.github.sweetzonzi.arms_core.common.part;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.machine_max.common.mech.assembly.ConnectionData;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPart;
import io.github.sweetzonzi.machine_max.common.mech.part.AbstractPartData;
import io.github.sweetzonzi.machine_max.common.mech.part.PartFactory;
import io.github.sweetzonzi.machine_max.common.mech.part.regular.RegularPartData;
import io.github.sweetzonzi.machine_max.util.data.PosRot;
import lombok.Getter;
import lombok.experimental.Accessors;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** 身体装配数据。成员列表按安装序排列，运行期附件只在服务端主线程编码时重新取值。 */
@Accessors(fluent = true)
public final class ArmsBodyData {
    @Getter private final UUID assemblyId;
    @Getter private final String name;
    @Getter private final UUID corePartId;
    @Getter private final List<AbstractPartData> parts;
    @Getter private final List<ConnectionData> connections;
    @Getter private final Optional<ResourceLocation> frameId;
    /** 只由绑定入口设置。读档数据、交接副本和网络数据均独立于核心的生命周期。 */
    private @Nullable ArmsCore source;
    /** 仅在读档到成功绑定之间保留，防止四元数反复归一化并保留暂时无法使用的内容字段。 */
    private @Nullable CompoundTag loadedTag;

    private static final Codec<ArmsBodyData> SERVER_CODEC = createCodec(false);
    private static final Codec<ArmsBodyData> CLIENT_CODEC = createCodec(true);

    // 存档记录两种受支持成员的种类，缺少内容包时也能读写数据。恢复时由 PartFactory 核对实际定义。
    private static final Codec<ArmsBodyData> STORED_BODY = bodyCodec(Codec.STRING.partialDispatch("kind",
            part -> {
                if (part instanceof BodyPartData) return DataResult.success(BodyPartType.KIND);
                if (part instanceof RegularPartData) return DataResult.success("regular");
                return DataResult.error(() -> "机体存档不支持该部件种类：" + part.registryKey);
            }, kind -> switch (kind) {
                case BodyPartType.KIND -> DataResult.success(MapCodec.assumeMapUnsafe(BodyPartData.CODEC));
                case "regular" -> DataResult.success(MapCodec.assumeMapUnsafe(RegularPartData.CODEC));
                default -> DataResult.error(() -> "未知的机体部件种类：" + kind);
            }));

    /** 主线程写盘时才采集运行状态。尚未成功恢复的附件逐字段保留输入标签。 */
    public static final Codec<ArmsBodyData> DISK_CODEC = CompoundTag.CODEC.flatXmap(
            tag -> STORED_BODY.parse(NbtOps.INSTANCE, tag).map(data -> {
                data.loadedTag = tag.copy();
                return data;
            }),
            data -> data.loadedTag != null ? DataResult.success(data.loadedTag.copy())
                    : STORED_BODY.encodeStart(NbtOps.INSTANCE, data.forDisk()).map(tag -> (CompoundTag) tag));

    /**
     * 主线程构造独立的装配数据。列表顺序决定恢复后的步态相位与子系统安装序。
     * @param assemblyId 装配体唯一身份
     * @param name 装配体名称
     * @param corePartId 成员中的核心部件身份
     * @param parts 按安装序排列的成员
     * @param connections 按接合序排列的连接
     * @param frameId 可选的素体定义
     */
    public ArmsBodyData(UUID assemblyId, String name, UUID corePartId, List<AbstractPartData> parts,
                        List<ConnectionData> connections, Optional<ResourceLocation> frameId) {
        this.assemblyId = java.util.Objects.requireNonNull(assemblyId, "assemblyId");
        this.name = name;
        this.corePartId = corePartId;
        this.parts = List.copyOf(parts);
        this.connections = List.copyOf(connections);
        this.frameId = frameId;
    }

    /**
     * 主线程采集核心当前组成及已发布的零件状态，不持有运行期引用。
     * @param core 尚未释放的装配体
     */
    public ArmsBodyData(ArmsCore core) {
        this(core.getAssemblyId(), core.getAssemblyName(), core.getCorePart().uuid,
                core.getTopology().nodes().stream().map(AbstractPart::save).toList(),
                core.getBodyLinks().stream().map(ArmsBodyAssembly.Link::save).toList(), core.getFrameId());
    }

    /**
     * 服务端主线程绑定时建立附件。脱离宿主时由宿主决定是否留下独立数据。
     * @param core 宿主正在承载的机体
     * @return 编码时从该核心采样的附件
     */
    public static ArmsBodyData attached(ArmsCore core) {
        ArmsBodyData data = core.saveBody();
        data.source = core;
        return data;
    }

    /**
     * 服务端主线程在写盘或转交宿主时读取。
     * @return 运行期机体的当前值，未入场数据直接沿用
     */
    private ArmsBodyData forDisk() {
        return source == null ? this : source.saveBody();
    }

    /** 以本端已发布的部件定义分派成员 Codec。 */
    public static Codec<ArmsBodyData> codec(boolean clientSide) {
        return clientSide ? CLIENT_CODEC : SERVER_CODEC;
    }

    private static Codec<ArmsBodyData> createCodec(boolean clientSide) {
        Codec<AbstractPartData> partCodec = new Codec<>() {
            @Override
            public <T> DataResult<Pair<AbstractPartData, T>> decode(DynamicOps<T> ops, T input) {
                return PartFactory.decodeData(clientSide, ops, input).map(part -> Pair.of(part, ops.empty()));
            }

            @Override
            public <T> DataResult<T> encode(AbstractPartData part, DynamicOps<T> ops, T prefix) {
                return PartFactory.encodeData(clientSide, ops, part).flatMap(ops::getMap)
                        .flatMap(map -> ops.mergeToMap(prefix, map));
            }
        };
        return bodyCodec(partCodec);
    }

    /**
     * 两端编解码线程复用的身体字段布局。
     * @param partCodec 成员种类的分派规则
     * @return 拒绝重复身份、非法连接与无效核心的编解码器
     */
    private static Codec<ArmsBodyData> bodyCodec(Codec<AbstractPartData> partCodec) {
        return RecordCodecBuilder.<ArmsBodyData>create(instance -> instance.group(
                UUIDUtil.CODEC.fieldOf("assembly_id").forGetter(ArmsBodyData::assemblyId),
                Codec.STRING.optionalFieldOf("name", "ArmsCore").forGetter(ArmsBodyData::name),
                UUIDUtil.CODEC.fieldOf("core_part").forGetter(ArmsBodyData::corePartId),
                partCodec.listOf().optionalFieldOf("parts", List.of()).forGetter(ArmsBodyData::parts),
                ConnectionData.CODEC.listOf().optionalFieldOf("connections", List.of()).forGetter(ArmsBodyData::connections),
                ResourceLocation.CODEC.optionalFieldOf("arms_frame").forGetter(ArmsBodyData::frameId)
        ).apply(instance, ArmsBodyData::new)).validate(ArmsBodyData::validate);
    }

    /** 校验保存数据的成员身份，结构和定义校验由恢复入口执行。 */
    public DataResult<ArmsBodyData> validate() {
        try {
            // 先排除重复身份，再验证核心确实属于这份成员集合。
            var ids = new HashSet<UUID>();
            boolean bodyCore = false;
            for (var part : parts) {
                UUID id = UUID.fromString(part.uuid);
                if (!ids.add(id)) return DataResult.error(() -> "身体部件 UUID 重复");
                if (id.equals(corePartId)) bodyCore = part instanceof BodyPartData;
            }
            if (!bodyCore) return DataResult.error(() -> "核心必须指向成员集合中的 BodyPart");
            var occupied = new HashSet<Endpoint>();
            for (var edge : connections) {
                var a = new Endpoint(edge.partUuidA, edge.subPartNameA, edge.advConnectorName);
                var b = new Endpoint(edge.partUuidS, edge.subPartNameS, edge.simpleConnectorName);
                if (a.part.equals(b.part) || !ids.contains(a.part) || !ids.contains(b.part)) {
                    return DataResult.error(() -> "连接必须指向两个不同的成员：" + edge);
                }
                if (!occupied.add(a) || !occupied.add(b)) return DataResult.error(() -> "连接点重复占用：" + edge);
                if (!validFrame(edge.posRotA) || !validFrame(edge.posRotS)) {
                    return DataResult.error(() -> "连接参考系无效：" + edge);
                }
            }
            return DataResult.success(this);
        } catch (IllegalArgumentException error) {
            return DataResult.error(() -> "身体部件 UUID 无效");
        }
    }

    private static boolean validFrame(PosRot frame) {
        var position = frame.getPosition();
        float rotationNorm = frame.getRotation().lengthSquared();
        return com.jme3.math.Vector3f.isValidVector(position) && Math.abs(rotationNorm - 1f) < 0.001f;
    }

    private record Endpoint(UUID part, String subPart, String connector) {}
}
