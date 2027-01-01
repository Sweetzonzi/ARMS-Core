package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.control.MotionEvent;
import io.github.sweetzonzi.arms_core.common.entity.ArmsEntity;
import io.github.sweetzonzi.arms_core.network.SyncedDataCodec;
import io.github.sweetzonzi.machine_max.network.payload.assembly.AssemblySync;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.syncher.SynchedEntityData.DataValue;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import it.unimi.dsi.fastutil.bytes.ByteImmutableList;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** 主线程同轮发布核心、动作与所有身体子件。只有实体拥有的机体携带壳 ID。 */
public record ArmsAssemblySyncPayload(
        int entityId, AssemblySync common, List<DataValue<?>> dirty, List<MotionEvent> events, boolean reset,
        ByteImmutableList phases
) implements CustomPacketPayload {
    public static final Type<ArmsAssemblySyncPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "arms_assembly_sync"));

    public ArmsAssemblySyncPayload(int entityId, AssemblySync common, List<DataValue<?>> dirty,
                                   List<MotionEvent> events, boolean reset) {
        this(entityId, common, dirty, events, reset, ByteImmutableList.of());
    }

    public ArmsAssemblySyncPayload {
        dirty = List.copyOf(dirty);
        events = List.copyOf(events);
    }

    public static ArmsAssemblySyncPayload collectChanges(ArmsCore core, int entityId,
                                                         List<MotionEvent> events, boolean reset) {
        return collectChanges(core, entityId, events, reset, ByteImmutableList.of());
    }

    public static ArmsAssemblySyncPayload collectChanges(ArmsCore core, int entityId,
                                                         List<MotionEvent> events, boolean reset, ByteImmutableList phases) {
        var dirty = core.getSyncedData().packDirty();
        if (dirty == null) dirty = List.of();
        var common = AssemblySync.collectChanges(core, reset || ArmsCore.containsPose(dirty));
        return new ArmsAssemblySyncPayload(entityId, common,
                common.repeatPose() ? dirty : core.withPoseHeartbeat(dirty), events, reset, phases);
    }

    public static final StreamCodec<RegistryFriendlyByteBuf, ArmsAssemblySyncPayload> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public @NotNull ArmsAssemblySyncPayload decode(RegistryFriendlyByteBuf buffer) {
            int entityId = buffer.readVarInt() - 1;
            var sync = AssemblySync.STREAM_CODEC.decode(buffer);
            var values = AssemblySync.readValues(buffer);
            var motion = SyncedDataCodec.readMotionBatch(buffer);
            return new ArmsAssemblySyncPayload(entityId, sync, values, motion.events(), motion.reset(), motion.phases());
        }

        @Override
        public void encode(RegistryFriendlyByteBuf buffer, ArmsAssemblySyncPayload payload) {
            buffer.writeVarInt(payload.entityId + 1);
            AssemblySync.STREAM_CODEC.encode(buffer, payload.common);
            AssemblySync.writeValues(buffer, payload.dirty);
            SyncedDataCodec.writeMotionBatch(buffer, payload.events, payload.reset, payload.phases);
        }
    };

    @Override
    public @NotNull Type<ArmsAssemblySyncPayload> type() {
        return TYPE;
    }

    public static void handle(ArmsAssemblySyncPayload payload, IPayloadContext context) {
        var level = context.player().level();
        ArmsCore core;
        if (payload.entityId == ArmsCoreCreatePayload.NO_HOST_ENTITY) {
            if (MechaCoreRegistry.queuePendingSync(level, payload)) return;
            core = MechaCoreRegistry.get(level, payload.common.assemblyId());
            if (core == null) {
                MechaCoreRegistry.reportUnknownSync(payload.common.assemblyId());
                return;
            }
        } else {
            if (!(level.getEntity(payload.entityId) instanceof ArmsEntity shell)) return;
            core = shell.getControlledArmsCore();
            if (core == null) {
                shell.queueClientDelta(payload);
                return;
            }
        }
        if (core.getLevel() == level) payload.applyTo(core);
    }

    /** 核心和子件的样本必须先入队，动作才能绑定同一个样本序号。 */
    public boolean applyTo(ArmsCore core) {
        if (common.repeatPose() && (reset || ArmsCore.containsPose(dirty))) return false;
        if (!common.applyTo(core, core.getSyncedData(), dirty)) return false;
        if (common.repeatPose()) core.repeatPresentationPose();
        core.receiveMotion(events, reset, phases);
        return true;
    }

    /** 客户端定义就绪前按字段保存末值，建成时一次应用。首次呈现只恢复持续动作。 */
    public static final class Pending {
        private ByteImmutableList phases = ByteImmutableList.of();
        private final Map<Integer, DataValue<?>> host = new LinkedHashMap<>();
        private final Map<Integer, PendingMember> members = new LinkedHashMap<>();

        /**
         * 客户端主线程接收玩家或实体的初值，后续增量按字段覆盖。
         * @param initial 非默认同步字段，空值表示全部采用默认值
         */
        public Pending(@Nullable List<DataValue<?>> initial) {
            if (initial != null) {
                for (var value : initial) host.putIfAbsent(value.id(), value);
            }
        }

        /** 定义加载期间，子件、各连接点和部件字段可以在不同 tick 到达。 */
        private static final class PendingMember {
            private final Map<Integer, DataValue<?>> fields = new LinkedHashMap<>();
            private final Map<Integer, Map<Integer, DataValue<?>>> connectors = new TreeMap<>();
            private Float staleness;
            private AssemblySync.Progress progress;

            void merge(AssemblySync.Entry entry) {
                for (var value : entry.values()) fields.put(value.id(), value);
                for (var connector : entry.connectors()) {
                    var state = connectors.computeIfAbsent(connector.index(), ignored -> new LinkedHashMap<>());
                    for (var value : connector.values()) state.put(value.id(), value);
                }
                if (entry.staleness() != null) staleness = entry.staleness();
                if (entry.progress() != null) progress = entry.progress();
            }

            AssemblySync.Entry entry(int id) {
                var points = new ArrayList<AssemblySync.Connector>(connectors.size());
                connectors.forEach((index, values) -> points.add(new AssemblySync.Connector(index, List.copyOf(values.values()))));
                return new AssemblySync.Entry(id, List.copyOf(fields.values()), points, staleness, progress);
            }
        }

        public void merge(ArmsAssemblySyncPayload payload) {
            phases = payload.phases;
            for (var value : payload.dirty) host.put(value.id(), value);
            for (var entry : payload.common.entries()) {
                members.computeIfAbsent(entry.id(), ignored -> new PendingMember()).merge(entry);
            }
        }

        /**
         * 客户端主线程在机体完成装配后一次写入初值和等待期间收到的增量。
         * @param core 已登记的镜像，成员身份不匹配时拒绝应用
         */
        public void apply(ArmsCore core) {
            List<AssemblySync.Entry> entries = new ArrayList<>(members.size());
            members.forEach((id, member) -> entries.add(member.entry(id)));
            var sync = new AssemblySync(core.getAssemblyId(), entries);
            if (!sync.applyTo(core, core.getSyncedData(), List.copyOf(host.values()))) {
                throw new IllegalArgumentException("机体初值与当前组成不匹配");
            }
            core.receiveMotion(List.of(), true, phases);
        }
    }
}
