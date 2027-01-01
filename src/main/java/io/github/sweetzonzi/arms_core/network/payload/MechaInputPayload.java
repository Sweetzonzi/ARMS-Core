package io.github.sweetzonzi.arms_core.network.payload;

import io.github.sweetzonzi.arms_core.common.control.WorldDirection;
import io.github.sweetzonzi.arms_core.ARMS;
import io.github.sweetzonzi.arms_core.common.ArmsCore;
import io.github.sweetzonzi.arms_core.common.MechaCoreRegistry;
import io.github.sweetzonzi.arms_core.common.MechaInputHandler;
import io.github.sweetzonzi.arms_core.common.control.MechaEvent;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import org.jetbrains.annotations.NotNull;

import net.minecraft.world.phys.Vec3;

import java.util.UUID;

/**
 * 机体控制意图。连续状态允许覆盖，离散事件按序号去重。
 *
 * @param coreId 受控装配体
 * @param moveWorld 当前世界水平移动方向，零向量表示无移动
 * @param facingWorld 指定的世界水平朝向，零向量表示自由转身
 * @param lookWorld 从眼位指向观察点的世界方向
 * @param glanceWorld 回望候选的世界方向，不提供时为零
 * @param keyFlags 持续按键意图位集
 * @param eventSeq 同一批事件的序号，重发期间保持不变
 * @param eventBits 事件位集，位序取 {@link MechaEvent#ordinal()}
 * @param dodgeWorld 闪避触发瞬间的世界水平单位方向，与连续移动独立
 * @param flightPitch 飞行视线俯仰角（度），向下为正，仅随飞行驾驶输入发送
 */
public record MechaInputPayload(
        UUID coreId,
        WorldDirection moveWorld,
        WorldDirection facingWorld,
        Vec3 lookWorld,
        Vec3 glanceWorld,
        int keyFlags,
        int eventSeq,
        int eventBits,
        WorldDirection dodgeWorld,
        float flightPitch
) implements CustomPacketPayload {

    /** 主线程创建无独立俯仰指令的输入包，轴向、按键和事件单位与主构造器一致。 */
    public MechaInputPayload(UUID coreId, WorldDirection moveWorld, WorldDirection facingWorld, Vec3 lookWorld,
                             Vec3 glanceWorld, int keyFlags, int eventSeq, int eventBits, WorldDirection dodgeWorld) {
        this(coreId, moveWorld, facingWorld, lookWorld, glanceWorld, keyFlags, eventSeq, eventBits, dodgeWorld, 0);
    }

    /** 飞行时水平朝向和俯仰共同表达驾驶视线，武器继续使用眼位射线。 */
    public static final int BIT_FLIGHT_VIEW = 1 << 10;
    /** 轮足方向驾驶精瞄时的前进和后退意图，水平视角与准星射线可独立变化。 */
    public static final int BIT_DRIVE_FORWARD = 1 << 11;
    public static final int BIT_DRIVE_BACKWARD = 1 << 12;

    /** 载荷 id */
    public static final Type<MechaInputPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ARMS.MOD_ID, "mecha_input"));

    /** 跳跃键按住（连续量） */
    public static final int BIT_JUMP = 1;
    /** 冲刺请求（连续量）：输入源想要冲刺；能否进入 sprint 由服务端步态图判定 */
    public static final int BIT_TRY_SPRINT = 1 << 1;
    /** 慢走请求（连续量）：精细移动，触发 creep gait */
    public static final int BIT_TRY_WALK = 1 << 2;
    /** 蹲伏请求（连续量）：驱动 posture stand ↔ crouch */
    public static final int BIT_TRY_CROUCH = 1 << 3;

    /** 主动交互及其朝向保持期间，允许超限转身。 */
    public static final int BIT_INTERACT = 1 << 4;
    /** 精瞄开关。独立于水平朝向和镜头过渡。 */
    public static final int BIT_AIM = 1 << 5;
    /** 1 号武器槽（主手 / LMB）持续扳机：按住为真，不是单发沿。 */
    public static final int BIT_WEAPON_1_FIRE = 1 << 6;
    /** 2 号武器槽（副手 / Smart RMB）持续扳机：按住为真。 */
    public static final int BIT_WEAPON_2_FIRE = 1 << 7;
    /** 3 号武器槽（左肩 / Q）持续扳机：按住为真。 */
    public static final int BIT_WEAPON_3_FIRE = 1 << 8;
    /** 4 号武器槽（右肩 / E）持续扳机：按住为真。 */
    public static final int BIT_WEAPON_4_FIRE = 1 << 9;

    /** 提取 4 路武器槽按住位掩码（bit 0..3 对应 WEAPON_1..4）。 */
    public int weaponTriggerMask() {
        return (keyFlags >>> 6) & 0xF;
    }

    /**
     * 服务端主线程解码轮足方向驾驶的纵向输入。
     * @return 前进为 1，倒车为 -1，未指定或两键抵消为 0
     */
    public int driveLongitudinal() {
        return ((keyFlags & BIT_DRIVE_FORWARD) != 0 ? 1 : 0) - ((keyFlags & BIT_DRIVE_BACKWARD) != 0 ? 1 : 0);
    }

    /** 没有闪避的包省略闪避向量。接收方按事件位读取，不依赖本地按键。 */
    public static final StreamCodec<RegistryFriendlyByteBuf, MechaInputPayload> STREAM_CODEC =
            new StreamCodec<>() {
                @Override
                public @NotNull MechaInputPayload decode(@NotNull RegistryFriendlyByteBuf buffer) {
                    UUID coreId = buffer.readUUID();
                    WorldDirection move = new WorldDirection(buffer.readFloat(), buffer.readFloat());
                    WorldDirection facing = new WorldDirection(buffer.readFloat(), buffer.readFloat());
                    Vec3 look = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
                    Vec3 glance = new Vec3(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
                    int keyFlags = buffer.readVarInt();
                    int eventSeq = buffer.readVarInt();
                    int eventBits = buffer.readVarInt();
                    WorldDirection dodge = (eventBits & (1 << MechaEvent.DODGE.ordinal())) == 0
                            ? WorldDirection.NONE : new WorldDirection(buffer.readFloat(), buffer.readFloat());
                    return new MechaInputPayload(coreId, move, facing, look, glance, keyFlags, eventSeq, eventBits, dodge,
                            (keyFlags & BIT_FLIGHT_VIEW) == 0 ? 0f : buffer.readFloat());
                }

                @Override
                public void encode(@NotNull RegistryFriendlyByteBuf buffer, @NotNull MechaInputPayload value) {
                    buffer.writeUUID(value.coreId());
                    buffer.writeFloat(value.moveWorld.x());
                    buffer.writeFloat(value.moveWorld.z());
                    buffer.writeFloat(value.facingWorld.x());
                    buffer.writeFloat(value.facingWorld.z());
                    buffer.writeFloat((float) value.lookWorld.x);
                    buffer.writeFloat((float) value.lookWorld.y);
                    buffer.writeFloat((float) value.lookWorld.z);
                    buffer.writeFloat((float) value.glanceWorld.x);
                    buffer.writeFloat((float) value.glanceWorld.y);
                    buffer.writeFloat((float) value.glanceWorld.z);
                    buffer.writeVarInt(value.keyFlags());
                    buffer.writeVarInt(value.eventSeq());
                    buffer.writeVarInt(value.eventBits());
                    if (value.hasEvent(MechaEvent.DODGE)) {
                        buffer.writeFloat(value.dodgeWorld.x());
                        buffer.writeFloat(value.dodgeWorld.z());
                    }
                    if ((value.keyFlags() & BIT_FLIGHT_VIEW) != 0) buffer.writeFloat(value.flightPitch());
                }
            };

    @Override
    public @NotNull Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    /** {@code eventBits} 中是否置位了给定事件的位。 */
    public boolean hasEvent(MechaEvent event) {
        return (eventBits & (1 << event.ordinal())) != 0;
    }

    /**
     * 服务端处理器：定位实例、校验控制权、合并环境状态后写入控制器。
     * <p>
     * 事件按序号差投递，因此重发窗口内的重复包不会重复触发（幂等）。
     */
    public static void handle(MechaInputPayload payload, IPayloadContext context) {
        ArmsCore core = MechaCoreRegistry.get(context.player().level(), payload.coreId());
        if (core == null) return;
        MechaInputHandler.apply(payload, core, context.player().getUUID());
    }
}
