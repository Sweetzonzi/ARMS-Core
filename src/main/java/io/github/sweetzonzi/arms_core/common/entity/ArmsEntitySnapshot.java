package io.github.sweetzonzi.arms_core.common.entity;

import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.control.attr.MechaBodyPreset;
import io.github.sweetzonzi.arms_core.common.part.ArmsBodyData;
import net.minecraft.core.Rotations;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * {@link ArmsEntity} 拥有的装配体快照：稳定身份、实体存档中的可持久身体数据，以及给新追踪客户端的
 * 完整同步初值。落盘投影只写版本、装配体 UUID 与身体数据；生成数据还额外携带同步初值，
 * 两者都不包含活对象或物理求解器状态。
 */
public record ArmsEntitySnapshot(int schemaVersion, UUID assemblyId, List<SynchedEntityData.DataValue<?>> initial,
                                 CompoundTag body) {
    public static final int SCHEMA_VERSION = 1;
    public static final int SPAWN_DATA_VERSION = 1;
    public static final String NBT_KEY = "ArmsCoreSnapshot";
    public static final String NBT_CORE_ID = "ArmsCoreId";
    public ArmsEntitySnapshot {
        if (schemaVersion != SCHEMA_VERSION) {
            throw new IllegalArgumentException("不支持的装配体快照版本：" + schemaVersion);
        }
        Objects.requireNonNull(assemblyId, "assemblyId");
        initial = List.copyOf(initial);
        body = Objects.requireNonNull(body, "body").copy();
    }

    /** 服务端主线程从稳定同步状态采样；调用时核心位姿与逻辑字段已经写入本 tick 的同步容器。 */
    public static ArmsEntitySnapshot capture(ArmsCore core) {
        if (core.getLevel().isClientSide()) throw new IllegalArgumentException("只有服务端核心能生成实体快照");
        List<SynchedEntityData.DataValue<?>> initial =
                core.withPoseHeartbeat(core.getSyncedData().getNonDefaultValues());
        return new ArmsEntitySnapshot(SCHEMA_VERSION, core.getAssemblyId(), initial, core.saveBodyTag());
    }

    public static ArmsEntitySnapshot fromDiskTag(CompoundTag tag) {
        if (!tag.contains("schema_version", Tag.TAG_INT) || !tag.hasUUID("assembly_id")
                || !tag.contains("body", Tag.TAG_COMPOUND)) {
            throw new IllegalArgumentException("装配体快照缺少版本、UUID 或身体数据");
        }
        return new ArmsEntitySnapshot(tag.getInt("schema_version"), tag.getUUID("assembly_id"), List.of(),
                tag.getCompound("body"));
    }

    public CompoundTag toDiskTag() {
        CompoundTag tag = new CompoundTag();
        tag.putInt("schema_version", SCHEMA_VERSION);
        tag.putUUID("assembly_id", assemblyId);
        tag.put("body", body.copy());
        return tag;
    }

    public ArmsBodyData decodeBody(boolean clientSide) {
        ArmsBodyData data = ArmsBodyData.codec(clientSide).parse(NbtOps.INSTANCE, body).getOrThrow();
        if (!assemblyId.equals(data.assemblyId())) {
            throw new IllegalArgumentException("身体组成 UUID 与快照身份不一致：" + data.assemblyId() + " / " + assemblyId);
        }
        return data;
    }

    /**
     * 存档快照没有同步初值：实体在运行期核心尚未水合时就进入追踪时，用实体当前落点与偏航
     * 补出一份自足的镜像初值；已有初值时原样返回。
     */
    public ArmsEntitySnapshot withPlacementSeed(Vec3 entityPosition, float yawDegrees) {
        if (!initial.isEmpty()) return this;
        List<SynchedEntityData.DataValue<?>> seed = new ArrayList<>(2);
        seed.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_POS,
                new Vector3f((float) entityPosition.x,
                        MechaBodyPreset.controllerCenterYFromFeet(entityPosition.y), (float) entityPosition.z)));
        seed.add(SynchedEntityData.DataValue.create(ArmsCore.DATA_YAW, new Rotations(0f, yawDegrees, 0f)));
        return new ArmsEntitySnapshot(schemaVersion, assemblyId, seed, body);
    }

}
